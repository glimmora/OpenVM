cmake_minimum_required(VERSION 3.22.1)

project("terminal")

include(ExternalProject)

# ─────────────────────────────────────────────────────────────────────────────
# OpenVM native runtime engines — REQUIRED, built from pinned sources by CI.
#
# Nothing here is committed to the repo (.gitignore excludes the .so outputs);
# every clean checkout rebuilds them from an exact upstream revision:
#
#   termux/proot  @ 313522956f1b189a231ae26e06b345c323eb8f44   (REQUIRED engine)
#     → libproot.so        ptrace rootless runtime (classic engine)
#     → libprootloader.so  guest ELF loader proot pokes in (app sets PROOT_LOADER)
#     → libtalloc.so.2     proot's only external dependency (hierarchical alloc)
#   samba talloc @ 2.4.2/2.5.0 tarball, pinned by sha256 below.
#
# 16 KB page alignment (Android 15+ on aarch64 kernels): every shared object we
# produce here is linked with -z max-page-size=16384. The bundled loader
# (libprootloader.so) is a freestanding static ET_EXEC linked by lld, whose
# aarch64 default max-page-size is 64 KB (≥ 16 KB); scripts/verify-apk-native.sh
# asserts the final p_align of everything that ships.
#
# Outputs are staged into app/src/main/jniLibs/arm64-v8a (NOT into
# CMAKE_LIBRARY_OUTPUT_DIRECTORY) so AGP packages them through the single
# jniLibs source set — avoiding "more than one file was found with OS
# independent path lib/arm64-v8a/libproot.so" packaging conflicts.
# ─────────────────────────────────────────────────────────────────────────────

set(OPENVM_PROOT_REPO "https://github.com/termux/proot.git" CACHE STRING "termux/proot upstream")
# Pinned supply-chain commit: termux/proot master HEAD as of 2026-12-09.
#   commit 313522956f1b189a231ae26e06b345c323eb8f44
#   "path: reach paths behind directories that cannot be stat()'d"
# (obtained via GitHub API / git ls-remote; bump deliberately with a comment.)
set(OPENVM_PROOT_GIT_TAG "313522956f1b189a231ae26e06b345c323eb8f44" CACHE STRING "pinned termux/proot commit")

# talloc 2.5.0 — sha256 verified against the samba.org tarball and identical to
# the termux-packages libtalloc recipe pin.
set(OPENVM_TALLOC_URL   "https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz" CACHE STRING "talloc source tarball")
set(OPENVM_TALLOC_SHA256 "912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007" CACHE STRING "talloc tarball sha256")

set(OPENVM_ALIGN_LDFLAGS "-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384")

# Standalone-cmake fallbacks (AGP always provides these for Android builds).
if(NOT CMAKE_LIBRARY_OUTPUT_DIRECTORY)
    set(CMAKE_LIBRARY_OUTPUT_DIRECTORY ${CMAKE_CURRENT_BINARY_DIR}/libs)
endif()
if(NOT CMAKE_MAKE_PROGRAM)
    set(CMAKE_MAKE_PROGRAM make)
endif()

# jniLibs staging dir (app/src/main/jniLibs) + arm64 ABI subfolder.
set(OPENVM_JNILIBS_DIR     ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs)
set(OPENVM_JNILIBS_ARM64   ${OPENVM_JNILIBS_DIR}/arm64-v8a)
file(MAKE_DIRECTORY ${OPENVM_JNILIBS_ARM64})

# NDK llvm binutils live next to the NDK clang driver.
get_filename_component(OPENVM_LLVM_BIN ${CMAKE_C_COMPILER} DIRECTORY)
set(OPENVM_OBJCOPY ${OPENVM_LLVM_BIN}/llvm-objcopy)
set(OPENVM_OBJDUMP ${OPENVM_LLVM_BIN}/llvm-objdump)
set(OPENVM_STRIP   ${OPENVM_LLVM_BIN}/llvm-strip)

# proot's GNUmakefile only appends "-Wall -Wextra -O2" via CFLAGS +=, and GNU
# make IGNORES in-makefile "+=" when a variable is set on the command line
# (verified: `make -f x.mk LDFLAGS=...` drops LDFLAGS += in the makefile).
# So every override below re-states the full flag set explicitly.
#
# This includes the makefile's own `CFLAGS += "-DPROOT_UNBUNDLE_LOADER=\"...\""`
# under `ifdef PROOT_UNBUNDLE_LOADER` — it is silently dropped for the same
# reason, so the define MUST be folded in here or src/execve/enter.c compiles
# extract_loader() (references _binary_loader_exe_* provided only by the
# embedded loader-wrapped.o, which the ifdef excludes) and the link FAILS.
# The value is only a compile-time fallback: at runtime proot resolves
# getenv("PROOT_LOADER") first, which the app always sets
# (ProotBinary.applyHostEnv → PROOT_LOADER=<nativeLibraryDir>/libprootloader.so).
set(OPENVM_PROOT_CFLAGS "-O2 -Wall -Wextra -DARG_MAX=131072 -DPROOT_UNBUNDLE_LOADER=\"/data/local/tmp/openvm-proot\"")
# Full link line: -ltalloc/-noexecstack are what the makefile would have added,
# plus the prefix we installed talloc into and the 16 KB alignment flags.
set(OPENVM_PROOT_LDFLAGS "-L${CMAKE_CURRENT_BINARY_DIR}/talloc-prefix/lib -ltalloc -Wl,-z,noexecstack ${OPENVM_ALIGN_LDFLAGS}")

# ─── talloc (proot dependency, built first) ─────────────────────────────────

# talloc's ./configure refuses to run target tests while cross-compiling; the
# canned answers below are the same termux-packages uses for NDK arm64.
file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/talloc-cross-answers.txt
"Checking uname sysname type: \"Linux\"
Checking uname machine type: \"dontcare\"
Checking uname release type: \"dontcare\"
Checking uname version type: \"dontcare\"
Checking simple C program: OK
building library support: OK
Checking for large file support: OK
Checking for -D_FILE_OFFSET_BITS=64: OK
Checking for WORDS_BIGENDIAN: OK
Checking for C99 vsnprintf: OK
Checking for HAVE_SECURE_MKSTEMP: OK
rpath library support: OK
-Wl,--version-script support: FAIL
Checking correct behavior of strtoll: OK
Checking correct behavior of strptime: OK
Checking for HAVE_IFACE_GETIFADDRS: OK
Checking for HAVE_IFACE_IFCONF: OK
Checking for HAVE_IFACE_IFREQ: OK
Checking getconf LFS_CFLAGS: OK
Checking for large file support without additional flags: OK
Checking for working strptime: OK
Checking for HAVE_SHARED_MMAP: OK
Checking for HAVE_MREMAP: OK
Checking for HAVE_INCOHERENT_MMAP: OK
Checking getconf large file support flags work: OK
")

# The runtime engines are arm64-only (the app never loads them on other ABIs —
# the E2E emulator build injects x86_64 purely so the APK is installable).
# Building them for any other ABI is both wrong (they would be staged into
# jniLibs/arm64-v8a mis-compiled) and wasteful; gate the whole engine build.
if(ANDROID_ABI STREQUAL "arm64-v8a")

ExternalProject_Add(talloc
    URL               ${OPENVM_TALLOC_URL}
    URL_HASH          SHA256=${OPENVM_TALLOC_SHA256}
    PREFIX            ${CMAKE_CURRENT_BINARY_DIR}/talloc
    INSTALL_DIR       ${CMAKE_CURRENT_BINARY_DIR}/talloc-prefix
    BUILD_IN_SOURCE   TRUE
    LOG_CONFIGURE     TRUE
    LOG_BUILD         TRUE
    LOG_INSTALL       TRUE
    CONFIGURE_COMMAND ${CMAKE_COMMAND} -E env
                          CC=${CMAKE_C_COMPILER}
                          AR=${OPENVM_LLVM_BIN}/llvm-ar
                          STRIP=${OPENVM_STRIP}
                          LDFLAGS=${OPENVM_ALIGN_LDFLAGS}
                      <SOURCE_DIR>/configure
                          --prefix=<INSTALL_DIR>
                          --disable-rpath
                          --disable-python
                          --cross-compile
                          --cross-answers=${CMAKE_CURRENT_BINARY_DIR}/talloc-cross-answers.txt
    BUILD_COMMAND     ${CMAKE_MAKE_PROGRAM}
    INSTALL_COMMAND  ${CMAKE_MAKE_PROGRAM} install
)

# ─── proot + loader ──────────────────────────────────────────────────────────
#
# PROOT_UNBUNDLE_LOADER makes the build produce a standalone src/loader/loader
# (the guest ELF trampoline) instead of embedding it in the proot binary, and
# makes proot read it from $PROOT_LOADER at runtime — exactly what the app does
# (ProotBinary.applyHostEnv sets PROOT_LOADER=<nativeLibraryDir>/libprootloader.so).
# The embedded fallback path below is only used if the env var is ever unset.
#
# `make proot` then builds loader/loader (64-bit). loader/loader-m32 (32-bit
# ARM compat) is NOT built at all: `HAS_LOADER_32BIT=` is passed as a
# command-line override, because the NDK's aarch64 clang cannot compile -m32
# and OpenVM ships arm64-only rootfs anyway (the app never sets PROOT_LOADER_32).
#
# LDFLAGS/CFLAGS are command-line overrides, so they must restate the makefile
# defaults (see comment above about GNU make `+=` being ignored). CPPFLAGS is
# deliberately NOT overridden — the makefile adds -D_FILE_OFFSET_BITS=64,
# -D_GNU_SOURCE and its own -I include paths there.

ExternalProject_Add(termux_proot
    DEPENDS           talloc
    GIT_REPOSITORY    ${OPENVM_PROOT_REPO}
    GIT_TAG           ${OPENVM_PROOT_GIT_TAG}
    PREFIX            ${CMAKE_CURRENT_BINARY_DIR}/termux-proot
    BUILD_IN_SOURCE   TRUE
    LOG_DOWNLOAD      TRUE
    LOG_BUILD         TRUE
    CONFIGURE_COMMAND ""
    BUILD_COMMAND     ${CMAKE_COMMAND} -E env
                          OBJCOPY=${OPENVM_OBJCOPY}
                          OBJDUMP=${OPENVM_OBJDUMP}
                          STRIP=${OPENVM_STRIP}
                      ${CMAKE_MAKE_PROGRAM} -C <SOURCE_DIR>/src V=1
                          CC=${CMAKE_C_COMPILER}
                          CFLAGS=${OPENVM_PROOT_CFLAGS}
                          LDFLAGS=${OPENVM_PROOT_LDFLAGS}
                          PROOT_UNBUNDLE_LOADER=/data/local/tmp/openvm-proot
                          HAS_LOADER_32BIT=
                          proot
    # Stage into jniLibs (packaged by AGP from the jniLibs source set).
    INSTALL_COMMAND   ${CMAKE_COMMAND} -E copy_if_different
                          <SOURCE_DIR>/src/proot
                          ${OPENVM_JNILIBS_ARM64}/libproot.so
    COMMAND           ${CMAKE_COMMAND} -E copy_if_different
                          <SOURCE_DIR>/src/loader/loader
                          ${OPENVM_JNILIBS_ARM64}/libprootloader.so
    # proot DT_NEEDED=libtalloc.so.2 — the app puts nativeLibraryDir on
    # LD_LIBRARY_PATH, so shipping the real (versioned) soname there resolves.
    COMMAND           ${CMAKE_COMMAND} -E copy_if_different
                          ${CMAKE_CURRENT_BINARY_DIR}/talloc-prefix/lib/libtalloc.so.2
                          ${OPENVM_JNILIBS_ARM64}/libtalloc.so.2
)

endif()

# Even when AGP builds a specific target instead of `all`, make sure the
# runtime engines are built before the terminal JNI lib is linked (arm64 only).
add_library(terminal SHARED terminal.cpp)
find_library(log-lib log)
target_link_libraries(terminal ${log-lib} android)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    add_dependencies(terminal termux_proot)
endif()
