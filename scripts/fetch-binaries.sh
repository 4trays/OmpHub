set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

ABI="${1:-${ABI:-arm64}}"
case "$ABI" in
  arm64) JNI_ABI="arm64-v8a";   TERMUX_ARCH="aarch64"; DEB_ARCH="arm64"; ELF_CLASS="02"; ELF_MACH="b7"; FILE_ARCH="aarch64" ;;
  armv7) JNI_ABI="armeabi-v7a"; TERMUX_ARCH="arm";     DEB_ARCH="armhf"; ELF_CLASS="01"; ELF_MACH="28"; FILE_ARCH="ARM" ;;
  *) echo "ABI harus arm64 atau armv7 (dapat: $ABI)"; exit 1 ;;
esac
echo ">> Target ABI: $ABI ($JNI_ABI)"

DEST="$ROOT/app/src/$ABI/jniLibs/$JNI_ABI"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$DEST"

for t in curl ar tar awk find od perl xz jq; do
  command -v "$t" >/dev/null || { echo "Butuh '$t'"; exit 1; }
done

TERMUX="https://packages.termux.dev/apt/termux-main"
echo ">> Mengambil indeks paket Termux ($TERMUX_ARCH)"
curl -fsSL "$TERMUX/dists/stable/main/binary-$TERMUX_ARCH/Packages" -o "$WORK/Packages"

termux_deb() {
  local pkg="$1" file
  file=$(awk -v p="$pkg" 'BEGIN{RS="";FS="\n"}
    { name=""; fn="";
      for(i=1;i<=NF;i++){
        if($i ~ /^Package: /)  name=substr($i,10);
        if($i ~ /^Filename: /) fn=substr($i,11);
      }
      if(name==p){print fn; exit} }' "$WORK/Packages")
  [ -n "$file" ] || { echo "Paket Termux '$pkg' tidak ditemukan"; exit 1; }
  echo ">> $pkg  ($file)"
  curl -fsSL "$TERMUX/$file" -o "$WORK/$pkg.deb"
  mkdir -p "$WORK/$pkg"
  ( cd "$WORK/$pkg" && ar x "../$pkg.deb" && tar xf data.tar.* )
}

termux_deb proot
P="$WORK/proot/data/data/com.termux/files/usr"
cp -L "$P/bin/proot" "$DEST/libproot.so"
cp -L "$P/libexec/proot/loader" "$DEST/libproot-loader.so"

termux_deb libtalloc
T="$WORK/libtalloc/data/data/com.termux/files/usr/lib"
cp -L "$(ls "$T"/libtalloc.so* | head -n1)" "$DEST/libtalloc.so"

SZ_BEFORE=$(wc -c < "$DEST/libproot.so")
perl -0777 -pi -e 's/libtalloc\.so\.2\0/libtalloc.so\0\0\0/g' "$DEST/libproot.so"
[ "$(wc -c < "$DEST/libproot.so")" = "$SZ_BEFORE" ] || { echo "Patch mengubah ukuran libproot.so, dibatalkan"; exit 1; }

termux_deb libandroid-shmem
S="$WORK/libandroid-shmem/data/data/com.termux/files/usr/lib"
cp -L "$(ls "$S"/libandroid-shmem.so* | head -n1)" "$DEST/libandroid-shmem.so"

echo ">> qemu-user-static ($DEB_ARCH)"

QEMU_SOURCE="${QEMU_SOURCE:-ubuntu}"
case "$QEMU_SOURCE" in
  ubuntu) MIRRORS="https://ports.ubuntu.com/ubuntu-ports/pool/universe/q/qemu http://ports.ubuntu.com/ubuntu-ports/pool/universe/q/qemu https://mirrors.ustc.edu.cn/ubuntu-ports/pool/universe/q/qemu https://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports/pool/universe/q/qemu https://mirrors.ocf.berkeley.edu/ubuntu-ports/pool/universe/q/qemu"
          command -v zstd >/dev/null || { echo "Butuh 'zstd' untuk paket Ubuntu"; exit 1; } ;;
  debian) MIRRORS="https://deb.debian.org/debian/pool/main/q/qemu" ;;
  *) echo "QEMU_SOURCE harus debian atau ubuntu"; exit 1 ;;
esac


ALL=""
BASE=""
for M in $MIRRORS; do
  echo "   sumber: $QEMU_SOURCE ($M)"
  ALL=$(curl -fsSL --retry 2 "$M/" 2>/dev/null | grep -o "qemu-user-static_[^\"]*_${DEB_ARCH}\\.deb" | sort -uV | tac || true)
  if [ -n "$ALL" ]; then BASE="$M"; break; fi
  echo "   mirror ini gagal/kosong, coba berikutnya"
done
[ -n "$BASE" ] || { echo "Semua mirror qemu-user-static gagal diakses"; exit 1; }
echo "   versi tersedia:"; echo "$ALL" | sed 's/^/     /'

if [ -n "${QEMU_VERSION:-}" ]; then
  LIST=$(echo "$ALL" | grep -F "qemu-user-static_${QEMU_VERSION}" || true)
  [ -n "$LIST" ] || { echo "Tidak ada qemu-user-static dengan awalan '$QEMU_VERSION'"; exit 1; }
else
  LIST="$ALL"
fi
[ -n "$LIST" ] || { echo "qemu-user-static arm64 tidak ditemukan di $BASE"; exit 1; }

is_target_elf() {
  [ "$(head -c4 "$1" 2>/dev/null | od -An -c | tr -d ' ')" = '177ELF' ] || return 1
  [ "$(od -An -tx1 -j4 -N1 "$1" | tr -d ' ')" = "$ELF_CLASS" ] || return 1
  [ "$(od -An -tx1 -j18 -N1 "$1" | tr -d ' ')" = "$ELF_MACH" ]
}

resolve_in_root() {
  local p="$1" root="$2" i=0 t
  while [ -L "$p" ] && [ "$i" -lt 10 ]; do
    t=$(readlink "$p")
    case "$t" in
      /*) p="$root$t" ;;
      *)  p="$(dirname "$p")/$t" ;;
    esac
    i=$((i + 1))
  done
  echo "$p"
}

FOUND=""
TRIES=0
for DEB in $LIST; do
  TRIES=$((TRIES + 1))
  [ "$TRIES" -le 8 ] || break
  echo "   coba $DEB"
  rm -rf "$WORK/qemu"
  mkdir -p "$WORK/qemu"
  curl -fsSL "$BASE/$DEB" -o "$WORK/qemu.deb" || continue
  ( cd "$WORK/qemu" && ar x ../qemu.deb && tar xf data.tar.* ) || continue

  while IFS= read -r Q; do
    R=$(resolve_in_root "$Q" "$WORK/qemu")
    if [ -f "$R" ] && is_target_elf "$R"; then
      FOUND="$R"
      break
    fi
  done < <(find "$WORK/qemu" \( -type f -o -type l \) \
             \( -name '*i386-binfmt-P' -o -name 'qemu-i386*' \))

  if [ -n "$FOUND" ]; then
    echo "   ditemukan: ${FOUND#$WORK/qemu}"
    break
  fi
  echo "   tidak ada binary qemu-i386 asli di $DEB; isi paket terkait i386:"
  find "$WORK/qemu" -name '*i386*' -exec ls -l {} \; | sed 's/^/     /'
  echo "   coba versi sebelumnya"
done

[ -n "$FOUND" ] || { echo "Tidak ada paket qemu-user-static arm64 yang berisi binary qemu-i386 yang valid"; exit 1; }
cp -L "$FOUND" "$DEST/libqemu-i386.so"

if [ "$ABI" = "arm64" ]; then
  echo ">> qemu-x86_64 (untuk server LAC, hanya arm64)"
  FOUND64=""
  while IFS= read -r Q; do
    R=$(resolve_in_root "$Q" "$WORK/qemu")
    if [ -f "$R" ] && is_target_elf "$R"; then
      FOUND64="$R"
      break
    fi
  done < <(find "$WORK/qemu" \( -type f -o -type l \) \
             \( -name '*x86_64-binfmt-P' -o -name 'qemu-x86_64*' \))
  [ -n "$FOUND64" ] || { echo "Binary qemu-x86_64 tidak ada di paket qemu-user-static"; exit 1; }
  echo "   ditemukan: ${FOUND64#$WORK/qemu}"
  cp -L "$FOUND64" "$DEST/libqemu-x86_64.so"
fi

ASSETS="$ROOT/app/src/main/assets"   
mkdir -p "$ASSETS"

echo ">> Rootfs Debian i386 (bundel APK, dari Docker Hub)"
REPO="i386/debian"; TAG="bookworm-slim"
REG="https://registry-1.docker.io/v2/$REPO"
ACCEPT="application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json"
TOKEN=$(curl -fsSL "https://auth.docker.io/token?service=registry.docker.io&scope=repository:$REPO:pull" | jq -r .token)
dh() { curl -fsSL -H "Authorization: Bearer $TOKEN" -H "Accept: $ACCEPT" "$@"; }

MANIFEST=$(dh "$REG/manifests/$TAG")
if echo "$MANIFEST" | jq -e 'has("manifests")' >/dev/null; then
  DIGEST=$(echo "$MANIFEST" | jq -r '[.manifests[] | select(.platform.os=="linux" and .platform.architecture=="386")][0].digest')
  [ -n "$DIGEST" ] && [ "$DIGEST" != "null" ] || { echo "linux/386 tidak ada di $REPO:$TAG"; exit 1; }
  MANIFEST=$(dh "$REG/manifests/$DIGEST")
fi
LAYER=$(echo "$MANIFEST" | jq -r '.layers[0].digest')
dh "$REG/blobs/$LAYER" -o "$ASSETS/rootfs-game.tar.gz"
tar -tzf "$ASSETS/rootfs-game.tar.gz" >/dev/null || { echo "rootfs-game.tar.gz rusak"; exit 1; }

echo ">> libatomic1 i386 (bundel APK, Ubuntu noble)"
ATOMIC_DEB=""
GCC_POOL=""
for MIRROR in "http://azure.archive.ubuntu.com/ubuntu" "https://mirrors.edge.kernel.org/ubuntu" "https://archive.ubuntu.com/ubuntu"; do
  GCC_POOL="$MIRROR/pool/main/g/gcc-14"
  echo "   coba mirror $MIRROR"
  ATOMIC_DEB=$(curl -fsSL --retry 2 "$GCC_POOL/" 2>/dev/null | grep -o 'libatomic1_14[^"]*24\.04[^"]*_i386\.deb' | sort -uV | tail -n1 || true)
  [ -n "$ATOMIC_DEB" ] && break
done
[ -n "$ATOMIC_DEB" ] || { echo "libatomic1 i386 tidak ditemukan di semua mirror Ubuntu"; exit 1; }
echo "   $ATOMIC_DEB"
curl -fsSL "$GCC_POOL/$ATOMIC_DEB" -o "$WORK/libatomic1.deb"
mkdir -p "$WORK/atomic"
( cd "$WORK/atomic" && ar x ../libatomic1.deb )
DATA=$(ls "$WORK"/atomic/data.tar.* | head -n1)
case "$DATA" in
  *.xz) cp "$DATA" "$ASSETS/libatomic1-i386.tar.xz" ;;
  *)    mkdir -p "$WORK/atomic/content"
        tar -xf "$DATA" -C "$WORK/atomic/content"
        tar -C "$WORK/atomic/content" -cJf "$ASSETS/libatomic1-i386.tar.xz" . ;;
esac
tar -tJf "$ASSETS/libatomic1-i386.tar.xz" > "$WORK/atomic.list"
grep -q 'libatomic\.so\.1' "$WORK/atomic.list" || { echo "libatomic.so.1 tidak ada di arsip"; cat "$WORK/atomic.list"; exit 1; }

echo ">> lac-mapsfix.so (shim LD_PRELOAD untuk LAC, dikompilasi di runner x86_64)"
command -v gcc >/dev/null || { echo "Butuh 'gcc'"; exit 1; }
cat > "$WORK/mapsfix.c" <<'MAPSFIX_EOF'
#define _GNU_SOURCE
#include <dlfcn.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <pthread.h>
#include <stdint.h>
#include <sys/resource.h>

/* qemu-user meniru /proc/self/maps sendiri dan crash (SIGSEGV addr 0x20).
   1) pthread_getattr_np() glibc membaca /proc/self/maps lewat fopen internal (tidak bisa
      di-interpose), jadi untuk thread utama diganti dengan perhitungan dari getrlimit.
   2) open/fopen biasa dialihkan ke /proc/thread-self/maps yang tidak dicegat qemu. */
static const char *fix(const char *p) {
    if (p) {
        if (strcmp(p, "/proc/self/maps") == 0) return "/proc/thread-self/maps";
        if (strcmp(p, "/proc/self/smaps") == 0) return "/proc/thread-self/smaps";
    }
    return p;
}

#define DEF_OPEN(NAME) \
int NAME(const char *p, int flags, ...) { \
    static int (*real)(const char *, int, ...); \
    unsigned int mode = 0; \
    if (!real) real = dlsym(RTLD_NEXT, #NAME); \
    if (flags & (O_CREAT | O_TMPFILE)) { \
        va_list a; va_start(a, flags); mode = va_arg(a, unsigned int); va_end(a); \
    } \
    return real(fix(p), flags, mode); \
}

#define DEF_OPENAT(NAME) \
int NAME(int dfd, const char *p, int flags, ...) { \
    static int (*real)(int, const char *, int, ...); \
    unsigned int mode = 0; \
    if (!real) real = dlsym(RTLD_NEXT, #NAME); \
    if (flags & (O_CREAT | O_TMPFILE)) { \
        va_list a; va_start(a, flags); mode = va_arg(a, unsigned int); va_end(a); \
    } \
    return real(dfd, fix(p), flags, mode); \
}

#define DEF_FOPEN(NAME) \
FILE *NAME(const char *p, const char *m) { \
    static FILE *(*real)(const char *, const char *); \
    if (!real) real = dlsym(RTLD_NEXT, #NAME); \
    return real(fix(p), m); \
}

DEF_OPEN(open)
DEF_OPEN(open64)
DEF_OPEN(__open_2)
DEF_OPEN(__open64_2)
DEF_OPENAT(openat)
DEF_OPENAT(openat64)
DEF_OPENAT(__openat_2)
DEF_OPENAT(__openat64_2)
DEF_FOPEN(fopen)
DEF_FOPEN(fopen64)

extern void *__libc_stack_end;
static pthread_t main_th;
__attribute__((constructor)) static void mapsfix_init(void) { main_th = pthread_self(); }

int pthread_getattr_np(pthread_t th, pthread_attr_t *attr) {
    static int (*real)(pthread_t, pthread_attr_t *);
    struct rlimit rl;
    size_t size = 8u << 20;
    uintptr_t top;
    if (!real) real = dlsym(RTLD_NEXT, "pthread_getattr_np");
    if (!pthread_equal(th, main_th)) return real(th, attr);
    if (getrlimit(RLIMIT_STACK, &rl) == 0 && rl.rlim_cur != RLIM_INFINITY && rl.rlim_cur >= (1u << 16))
        size = (size_t)rl.rlim_cur;
    if (size > (64u << 20)) size = 64u << 20;
    top = ((uintptr_t)__libc_stack_end | 4095) + 1;
    pthread_attr_init(attr);
    return pthread_attr_setstack(attr, (void *)(top - size), size);
}
MAPSFIX_EOF
gcc -shared -fPIC -O2 -U_FORTIFY_SOURCE -o "$ASSETS/lac-mapsfix.so" "$WORK/mapsfix.c" -ldl -lpthread
[ -s "$ASSETS/lac-mapsfix.so" ] || { echo "Gagal mengompilasi lac-mapsfix.so"; exit 1; }

ls -la "$ASSETS"

chmod 755 "$DEST"/*.so
echo
echo ">> Selesai:"
ls -la "$DEST"

if command -v file >/dev/null; then
  echo; echo ">> Cek arsitektur (harus $FILE_ARCH):"
  file "$DEST"/*.so
fi

if command -v readelf >/dev/null; then
  echo; echo ">> Cek dependency (harus ada di APK atau berupa library sistem Android):"
  SYS=" libc.so libdl.so libm.so liblog.so libz.so "
  MISSING=0
  for so in "$DEST"/*.so; do
    case "$(basename "$so")" in libqemu-i386.so|libqemu-x86_64.so|libproot-loader.so) continue ;; esac
    for need in $(readelf -d "$so" | sed -n 's/.*Shared library: \[\(.*\)\]/\1/p'); do
      if [ -f "$DEST/$need" ] || [[ "$SYS" == *" $need "* ]]; then continue; fi
      echo "   KURANG: $(basename "$so") butuh $need"
      MISSING=1
    done
  done
  [ "$MISSING" = 0 ] || { echo "Ada dependency yang belum disertakan di APK"; exit 1; }
  echo "   semua dependency terpenuhi"
fi