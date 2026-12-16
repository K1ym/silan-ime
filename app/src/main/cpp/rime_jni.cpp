#include <jni.h>
#include <rime_api.h>

#include <mutex>
#include <string>

namespace {

RimeApi* rime() {
  static RimeApi* api = rime_get_api();
  return api;
}

std::mutex mu;
bool initialized = false;
RimeSessionId session = 0;

bool ensureSessionLocked(const std::string& preferredSchema = {}) {
  if (!initialized) return false;
  if (!session || !rime()->find_session(session)) {
    session = rime()->create_session();
    if (session && !preferredSchema.empty()) {
      rime()->select_schema(session, preferredSchema.c_str());
    }
  }
  return session != 0;
}

// NewStringUTF expects modified UTF-8 and mangles characters outside the BMP.
jstring toJString(JNIEnv* env, const char* s) {
  std::u16string out;
  if (s) {
    const auto* p = reinterpret_cast<const unsigned char*>(s);
    while (*p) {
      char32_t c = *p++;
      int extra = c >= 0xF0 ? 3 : c >= 0xE0 ? 2 : c >= 0xC0 ? 1 : 0;
      if (extra) c &= (0x3F >> extra);
      for (int i = 0; i < extra && (*p & 0xC0) == 0x80; ++i) c = (c << 6) | (*p++ & 0x3F);
      if (c >= 0x10000) {
        c -= 0x10000;
        out.push_back(static_cast<char16_t>(0xD800 + (c >> 10)));
        out.push_back(static_cast<char16_t>(0xDC00 + (c & 0x3FF)));
      } else {
        out.push_back(static_cast<char16_t>(c));
      }
    }
  }
  return env->NewString(reinterpret_cast<const jchar*>(out.data()), static_cast<jsize>(out.size()));
}

std::string fromJString(JNIEnv* env, jstring s) {
  const char* c = env->GetStringUTFChars(s, nullptr);
  std::string out(c);
  env->ReleaseStringUTFChars(s, c);
  return out;
}

}  // namespace

extern "C" {

// Blocks while Rime compiles schemas and dictionaries; call off the main thread.
JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_nativeStart(
    JNIEnv* env, jobject, jstring sharedDir, jstring userDir, jstring logDir, jboolean fullCheck) {
  std::lock_guard<std::mutex> lock(mu);
  if (initialized && ensureSessionLocked()) return JNI_TRUE;
  static std::string shared, user, log;
  shared = fromJString(env, sharedDir);
  user = fromJString(env, userDir);
  log = fromJString(env, logDir);

  RIME_STRUCT(RimeTraits, traits);
  traits.shared_data_dir = shared.c_str();
  traits.user_data_dir = user.c_str();
  traits.log_dir = log.c_str();
  traits.distribution_name = "Silan";
  traits.distribution_code_name = "silan-ime";
  traits.distribution_version = "0.1.0";
  traits.app_name = "rime.silan";
  traits.min_log_level = 2;

  rime()->setup(&traits);
  rime()->initialize(&traits);
  if (rime()->start_maintenance(fullCheck ? True : False)) rime()->join_maintenance_thread();
  session = rime()->create_session();
  initialized = (session != 0);
  return initialized ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_processKey(JNIEnv*, jobject, jint keycode, jint mask) {
  std::lock_guard<std::mutex> lock(mu);
  return session && rime()->process_key(session, keycode, mask) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL Java_io_silan_ime_rime_Rime_takeCommit(JNIEnv* env, jobject) {
  std::lock_guard<std::mutex> lock(mu);
  if (!session) return nullptr;
  RIME_STRUCT(RimeCommit, commit);
  if (!rime()->get_commit(session, &commit)) return nullptr;
  jstring text = toJString(env, commit.text);
  rime()->free_commit(&commit);
  return text;
}

JNIEXPORT jstring JNICALL Java_io_silan_ime_rime_Rime_preedit(JNIEnv* env, jobject) {
  std::lock_guard<std::mutex> lock(mu);
  if (!session) return toJString(env, "");
  RIME_STRUCT(RimeContext, ctx);
  if (!rime()->get_context(session, &ctx)) return toJString(env, "");
  jstring text = toJString(env, ctx.composition.preedit);
  rime()->free_context(&ctx);
  return text;
}

JNIEXPORT jobjectArray JNICALL Java_io_silan_ime_rime_Rime_candidates(JNIEnv* env, jobject) {
  std::lock_guard<std::mutex> lock(mu);
  jclass stringClass = env->FindClass("java/lang/String");
  RIME_STRUCT(RimeContext, ctx);
  if (!session || !rime()->get_context(session, &ctx)) return env->NewObjectArray(0, stringClass, nullptr);
  jobjectArray out = env->NewObjectArray(ctx.menu.num_candidates, stringClass, nullptr);
  for (int i = 0; i < ctx.menu.num_candidates; ++i) {
    jstring s = toJString(env, ctx.menu.candidates[i].text);
    env->SetObjectArrayElement(out, i, s);
    env->DeleteLocalRef(s);
  }
  rime()->free_context(&ctx);
  return out;
}

JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_selectCandidate(JNIEnv*, jobject, jint index) {
  std::lock_guard<std::mutex> lock(mu);
  return session && rime()->select_candidate_on_current_page(session, index) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_deleteCandidate(JNIEnv*, jobject, jint index) {
  std::lock_guard<std::mutex> lock(mu);
  if (!session || index < 0) return JNI_FALSE;
  auto* api = rime();
  if (!RIME_API_AVAILABLE(api, delete_candidate_on_current_page)) return JNI_FALSE;
  return api->delete_candidate_on_current_page(session, static_cast<size_t>(index)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_changePage(JNIEnv*, jobject, jboolean backward) {
  std::lock_guard<std::mutex> lock(mu);
  return session && rime()->change_page(session, backward ? True : False) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL Java_io_silan_ime_rime_Rime_rawInput(JNIEnv* env, jobject) {
  std::lock_guard<std::mutex> lock(mu);
  return toJString(env, session ? rime()->get_input(session) : "");
}

JNIEXPORT void JNICALL Java_io_silan_ime_rime_Rime_clearComposition(JNIEnv*, jobject) {
  std::lock_guard<std::mutex> lock(mu);
  if (session) rime()->clear_composition(session);
}

// Runs RimeSyncUserData and recreates the session if maintenance invalidated it; call off the main thread.
JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_syncUserData(JNIEnv*, jobject) {
  std::lock_guard<std::mutex> lock(mu);
  if (!initialized) return JNI_FALSE;
  std::string savedSchema;
  if (session) {
    char buf[128] = {0};
    if (rime()->get_current_schema(session, buf, sizeof(buf))) savedSchema = buf;
  }
  Bool ok = rime()->sync_user_data();
  rime()->join_maintenance_thread();
  ensureSessionLocked(savedSchema);
  return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_io_silan_ime_rime_Rime_setOption(
    JNIEnv* env, jobject, jstring option, jboolean value) {
  std::lock_guard<std::mutex> lock(mu);
  if (!ensureSessionLocked()) return;
  std::string opt = fromJString(env, option);
  rime()->set_option(session, opt.c_str(), value ? True : False);
}

JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_getOption(
    JNIEnv* env, jobject, jstring option) {
  std::lock_guard<std::mutex> lock(mu);
  if (!ensureSessionLocked()) return JNI_FALSE;
  std::string opt = fromJString(env, option);
  return rime()->get_option(session, opt.c_str()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_io_silan_ime_rime_Rime_selectSchema(
    JNIEnv* env, jobject, jstring schemaId) {
  std::lock_guard<std::mutex> lock(mu);
  if (!ensureSessionLocked()) return JNI_FALSE;
  std::string id = fromJString(env, schemaId);
  return rime()->select_schema(session, id.c_str()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL Java_io_silan_ime_rime_Rime_currentSchema(JNIEnv* env, jobject) {
  std::lock_guard<std::mutex> lock(mu);
  if (!ensureSessionLocked()) return toJString(env, "");
  char buf[128] = {0};
  if (!rime()->get_current_schema(session, buf, sizeof(buf))) return toJString(env, "");
  return toJString(env, buf);
}

}  // extern "C"
