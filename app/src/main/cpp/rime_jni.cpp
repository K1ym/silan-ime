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
RimeSessionId session = 0;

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
  if (session) return JNI_TRUE;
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
  return session ? JNI_TRUE : JNI_FALSE;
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

}  // extern "C"
