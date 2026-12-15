cmake_minimum_required(VERSION 3.24)
project(silan_rime CXX)
set(CMAKE_CXX_STANDARD 17)

if(NOT EXISTS "${PREBUILT_DIR}/librime/${ANDROID_ABI}/lib/librime.a")
  message(FATAL_ERROR "librime prebuilts missing: run scripts/fetch-deps.sh")
endif()
set(P "${PREBUILT_DIR}")
set(A "${ANDROID_ABI}")

add_library(Rime_static STATIC IMPORTED)
set_target_properties(Rime_static PROPERTIES
  IMPORTED_LOCATION "${P}/librime/${A}/lib/librime.a"
  INTERFACE_INCLUDE_DIRECTORIES "${P}/librime/${A}/include")

add_library(silan_rime SHARED rime_jni.cpp)
# librime registers its modules from static initializers, so the whole archive must be kept.
target_link_libraries(silan_rime PRIVATE
  "$<LINK_LIBRARY:WHOLE_ARCHIVE,Rime_static>"
  "${P}/glog/${A}/lib/libglog.a"
  "${P}/leveldb/${A}/lib/libleveldb.a"
  "${P}/lua/${A}/lib/liblua_static.a"
  "${P}/marisa/${A}/lib/libmarisa.a"
  "${P}/opencc/${A}/lib/libopencc.a"
  "${P}/yaml-cpp/${A}/lib/libyaml-cpp.a"
  "${P}/boost/${A}/lib/libboost_iostreams.a"
  "${P}/boost/${A}/lib/libboost_random.a"
  "${P}/boost/${A}/lib/libboost_container.a"
  log z dl)
