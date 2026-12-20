//! RFC 9449 DPoP Proof Signer (ES256 / P-256 + 64-byte IEEE P1363 raw R||S signature),
//! matching Silan v0.3 backend (`packages/ports/src/ime/dpop.ts`) and Android `DpopSigner.kt`.

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use p256::ecdsa::signature::Signer;
use p256::ecdsa::{Signature, SigningKey, VerifyingKey};
use p256::pkcs8::{DecodePrivateKey, EncodePrivateKey, LineEnding};
use rand_core::OsRng;
use serde_json::json;
use sha2::{Digest, Sha256};
use std::time::{SystemTime, UNIX_EPOCH};
use uuid::Uuid;

#[derive(Clone)]
pub struct DpopSigner {
    signing_key: SigningKey,
}

impl DpopSigner {
    pub fn generate() -> Self {
        Self {
            signing_key: SigningKey::random(&mut OsRng),
        }
    }

    pub fn from_pkcs8_pem(pem: &str) -> Result<Self, String> {
        let signing_key =
            SigningKey::from_pkcs8_pem(pem).map_err(|e| format!("invalid DPoP PKCS#8 PEM: {e}"))?;
        Ok(Self { signing_key })
    }

    pub fn to_pkcs8_pem(&self) -> Result<String, String> {
        self.signing_key
            .to_pkcs8_pem(LineEnding::LF)
            .map(|z| z.to_string())
            .map_err(|e| format!("failed to export DPoP PEM: {e}"))
    }

    pub fn public_jwk_xy(&self) -> Result<(String, String), String> {
        let vk: VerifyingKey = *self.signing_key.verifying_key();
        let pt = vk.to_encoded_point(false);
        let x = pt.x().ok_or("missing P-256 x coord")?;
        let y = pt.y().ok_or("missing P-256 y coord")?;
        Ok((URL_SAFE_NO_PAD.encode(x), URL_SAFE_NO_PAD.encode(y)))
    }

    /// RFC 7638 JWK SHA-256 thumbprint (`jkt`) for P-256 keys (lexicographical key order).
    pub fn jwk_thumbprint(&self) -> Result<String, String> {
        let (x, y) = self.public_jwk_xy()?;
        let canonical = format!(r#"{{"crv":"P-256","kty":"EC","x":"{x}","y":"{y}"}}"#);
        let digest = Sha256::digest(canonical.as_bytes());
        Ok(URL_SAFE_NO_PAD.encode(digest))
    }

    /// Creates a signed RFC 9449 `dpop+jwt` proof.
    /// Pass `access_token = None` for `/oauth/token`; pass `Some(token)` for resource requests (`ath`).
    pub fn create_proof(
        &self,
        method: &str,
        url: &str,
        access_token: Option<&str>,
    ) -> Result<String, String> {
        let (x, y) = self.public_jwk_xy()?;
        let htm = method.to_ascii_uppercase();
        let htu = strip_query_and_fragment(url);
        let iat = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        let jti = Uuid::new_v4().to_string();

        let header = json!({
            "typ": "dpop+jwt",
            "alg": "ES256",
            "jwk": {
                "kty": "EC",
                "crv": "P-256",
                "x": x,
                "y": y,
            }
        });

        let mut claims = serde_json::Map::new();
        claims.insert("jti".into(), json!(jti));
        claims.insert("htm".into(), json!(htm));
        claims.insert("htu".into(), json!(htu));
        claims.insert("iat".into(), json!(iat));
        if let Some(tok) = access_token {
            if !tok.is_empty() {
                let ath = URL_SAFE_NO_PAD.encode(Sha256::digest(tok.as_bytes()));
                claims.insert("ath".into(), json!(ath));
            }
        }

        let header_b64 = URL_SAFE_NO_PAD.encode(
            serde_json::to_vec(&header).map_err(|e| format!("header serialize: {e}"))?,
        );
        let payload_b64 = URL_SAFE_NO_PAD.encode(
            serde_json::to_vec(&serde_json::Value::Object(claims))
                .map_err(|e| format!("claims serialize: {e}"))?,
        );
        let signing_input = format!("{header_b64}.{payload_b64}");

        // p256::ecdsa::Signature::to_bytes() outputs fixed 64-byte IEEE P1363 R||S directly.
        let sig: Signature = self.signing_key.sign(signing_input.as_bytes());
        let sig_b64 = URL_SAFE_NO_PAD.encode(sig.to_bytes());
        Ok(format!("{signing_input}.{sig_b64}"))
    }
}

/// Strips `?query` and `#fragment` per RFC 9449 §4.2 (`htu`).
pub fn strip_query_and_fragment(url: &str) -> String {
    let end = url.find(['?', '#']).unwrap_or(url.len());
    url[..end].to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    use p256::ecdsa::signature::Verifier;

    #[test]
    fn generates_valid_rfc9449_es256_proof_with_and_without_ath() {
        let signer = DpopSigner::generate();
        let pem = signer.to_pkcs8_pem().unwrap();
        let restored = DpopSigner::from_pkcs8_pem(&pem).unwrap();
        assert_eq!(
            signer.jwk_thumbprint().unwrap(),
            restored.jwk_thumbprint().unwrap()
        );

        let token_proof = restored
            .create_proof("post", "https://silan.example/oauth/token?foo=1", None)
            .unwrap();
        let parts: Vec<&str> = token_proof.split('.').collect();
        assert_eq!(parts.len(), 3);

        let header: serde_json::Value =
            serde_json::from_slice(&URL_SAFE_NO_PAD.decode(parts[0]).unwrap()).unwrap();
        assert_eq!(header["typ"], "dpop+jwt");
        assert_eq!(header["alg"], "ES256");
        assert_eq!(header["jwk"]["kty"], "EC");
        assert_eq!(header["jwk"]["crv"], "P-256");

        let claims: serde_json::Value =
            serde_json::from_slice(&URL_SAFE_NO_PAD.decode(parts[1]).unwrap()).unwrap();
        assert_eq!(claims["htm"], "POST");
        assert_eq!(claims["htu"], "https://silan.example/oauth/token");
        assert!(claims.get("ath").is_none());

        let sig_bytes = URL_SAFE_NO_PAD.decode(parts[2]).unwrap();
        assert_eq!(sig_bytes.len(), 64, "ES256 JWS signature must be 64B P1363");
        let sig = Signature::from_slice(&sig_bytes).unwrap();
        let input = format!("{}.{}", parts[0], parts[1]);
        restored
            .signing_key
            .verifying_key()
            .verify(input.as_bytes(), &sig)
            .unwrap();

        let res_proof = restored
            .create_proof("POST", "https://silan.example/api/ime/assist", Some("tok-1"))
            .unwrap();
        let res_parts: Vec<&str> = res_proof.split('.').collect();
        let res_claims: serde_json::Value =
            serde_json::from_slice(&URL_SAFE_NO_PAD.decode(res_parts[1]).unwrap()).unwrap();
        let expected_ath = URL_SAFE_NO_PAD.encode(Sha256::digest(b"tok-1"));
        assert_eq!(res_claims["ath"], expected_ath);
    }
}
