package io.silan.ime.voice

import java.net.URI
import java.util.Locale

data class VoiceModelFileSpec(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
)

data class VoiceModelSpec(
    val id: String,
    val displayName: String,
    val version: String,
    val license: String,
    val sampleRate: Int,
    val featureDim: Int,
    val chunkMs: Int,
    val hasPunctuation: Boolean,
    val encoderFile: String,
    val decoderFile: String,
    val joinerFile: String,
    val tokensFile: String,
    val officialTarballUrl: String,
    val officialTarballSha256: String,
    val mirrorBaseUrls: List<String>,
    val files: List<VoiceModelFileSpec>,
) {
    val totalBytes: Long
        get() = files.sumOf { it.sizeBytes }

    fun urlFor(mirrorBaseUrl: String, fileName: String): String =
        "${mirrorBaseUrl.trimEnd('/')}/$fileName"
}

/**
 * Pinned on-device streaming ASR model manifests.
 *
 * Supply-chain rule: every per-file byte size and SHA-256 digest below is computed directly
 * from the official k2-fsa GitHub Release tarball (verified against its release digest).
 * Mirrors are used solely as transport and are strictly verified against these digests.
 */
object VoiceModelManifest {
    val X_ASR_480MS_ZH_EN_PUNCT_INT8 = VoiceModelSpec(
        id = "x-asr-480ms-zh-en-punct-int8-2026-06-05",
        displayName = "中英双语流式模型（自带标点）",
        version = "2026-06-05",
        license = "Apache-2.0",
        sampleRate = 16_000,
        featureDim = 80,
        chunkMs = 480,
        hasPunctuation = true,
        encoderFile = "encoder.int8.onnx",
        decoderFile = "decoder.onnx",
        joinerFile = "joiner.int8.onnx",
        tokensFile = "tokens.txt",
        officialTarballUrl =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2",
        officialTarballSha256 = "fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74",
        mirrorBaseUrls = listOf(
            "https://hf-mirror.com/lorneluo/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05/resolve/main",
            "https://modelscope.cn/models/lorneluo/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05/resolve/master",
            "https://huggingface.co/lorneluo/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05/resolve/main",
        ),
        files = listOf(
            VoiceModelFileSpec(
                name = "encoder.int8.onnx",
                sizeBytes = 155_278_641L,
                sha256 = "908596dcc137a73b95be908ca55e88caa1b3dbbe8027c171615f4b0609c5eb1e",
            ),
            VoiceModelFileSpec(
                name = "decoder.onnx",
                sizeBytes = 11_309_084L,
                sha256 = "a1cbc9eac2d5e3fb6617a218c67ad6daaa7f4e0fd225f08b2c22ab0413c8c257",
            ),
            VoiceModelFileSpec(
                name = "joiner.int8.onnx",
                sizeBytes = 2_581_422L,
                sha256 = "aedb7fa697b2ab43f20499826fff7c997eea7d67db77be97769aeeeb726e63b3",
            ),
            VoiceModelFileSpec(
                name = "tokens.txt",
                sizeBytes = 58_806L,
                sha256 = "b818a60878b9aae978cbb8ad594acbd403d76d1af2e31ef4197c84e2dbdba27c",
            ),
        ),
    )

    val DEFAULT: VoiceModelSpec = X_ASR_480MS_ZH_EN_PUNCT_INT8

    val ALL: List<VoiceModelSpec> = listOf(X_ASR_480MS_ZH_EN_PUNCT_INT8)

    fun byId(id: String?): VoiceModelSpec =
        ALL.firstOrNull { it.id == id } ?: DEFAULT

    fun isValidSha256(digest: String): Boolean =
        digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' }

    fun isValidFileName(name: String): Boolean =
        name.isNotBlank() &&
            !name.contains('/') &&
            !name.contains('\\') &&
            name != "." &&
            name != ".." &&
            !name.contains("..")

    fun isValidMirrorUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.US)
            (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    /** Returns a list of structural validation errors; empty means valid. */
    fun validate(spec: VoiceModelSpec): List<String> = buildList {
        if (spec.id.isBlank() || !isValidFileName(spec.id)) {
            add("Invalid model id: '${spec.id}'")
        }
        if (spec.sampleRate <= 0) add("Invalid sampleRate: ${spec.sampleRate}")
        if (spec.featureDim <= 0) add("Invalid featureDim: ${spec.featureDim}")
        if (!isValidSha256(spec.officialTarballSha256)) {
            add("Invalid officialTarballSha256")
        }
        if (spec.mirrorBaseUrls.isEmpty()) {
            add("mirrorBaseUrls must not be empty")
        } else {
            spec.mirrorBaseUrls.forEachIndexed { idx, url ->
                if (!isValidMirrorUrl(url)) add("Invalid mirror URL at index $idx: $url")
            }
        }
        if (spec.files.isEmpty()) {
            add("files must not be empty")
        }
        val names = HashSet<String>()
        for (file in spec.files) {
            if (!isValidFileName(file.name)) add("Invalid file name: '${file.name}'")
            if (!names.add(file.name)) add("Duplicate file name: '${file.name}'")
            if (file.sizeBytes <= 0L) add("Non-positive sizeBytes for '${file.name}'")
            if (!isValidSha256(file.sha256)) add("Invalid sha256 for '${file.name}'")
        }
        val required = listOf(spec.encoderFile, spec.decoderFile, spec.joinerFile, spec.tokensFile)
        for (req in required) {
            if (req !in names) add("Required model file missing from manifest: '$req'")
        }
    }
}
