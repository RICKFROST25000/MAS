#!/usr/bin/env bash
set -euo pipefail

AAR="app/libs/tun2socks.aar"
ARM64_SO="app/src/main/jniLibs/arm64-v8a/libmasterdnsvpn.so"
ARMV7_SO="app/src/main/jniLibs/armeabi-v7a/libmasterdnsvpn.so"
OUT_DIR="build/native-staging"
SUM_FILE="${OUT_DIR}/SHA256SUMS.txt"

mkdir -p "${OUT_DIR}"

echo "=== Verifying staged native artifacts ==="
for f in "${AAR}" "${ARM64_SO}" "${ARMV7_SO}"; do
  if [[ ! -f "${f}" ]]; then
    echo "ERROR: Missing required native artifact: ${f}" >&2
    exit 1
  fi
done

# Verify tun2socks.aar is a valid zip archive containing arm64-v8a & armeabi-v7a JNI libs
if command -v unzip >/dev/null 2>&1; then
  unzip -t "${AAR}" >/dev/null
  AAR_LIST=$(unzip -Z1 "${AAR}")
  echo "${AAR_LIST}" | grep -q "jni/arm64-v8a/" || { echo "ERROR: tun2socks.aar missing arm64-v8a" >&2; exit 1; }
  echo "${AAR_LIST}" | grep -q "jni/armeabi-v7a/" || { echo "ERROR: tun2socks.aar missing armeabi-v7a" >&2; exit 1; }
fi

# Verify ELF architectures
if command -v file >/dev/null 2>&1; then
  ARM64_INFO=$(file "${ARM64_SO}")
  ARMV7_INFO=$(file "${ARMV7_SO}")
  echo "ARM64: ${ARM64_INFO}"
  echo "ARMv7: ${ARMV7_INFO}"
  echo "${ARM64_INFO}" | grep -qi "ARM aarch64" || { echo "ERROR: ${ARM64_SO} is not ELF aarch64" >&2; exit 1; }
  echo "${ARMV7_INFO}" | grep -qiE "ARM, EABI5|32-bit.*ARM" || { echo "ERROR: ${ARMV7_SO} is not ELF ARMv7" >&2; exit 1; }
fi

# Generate and verify SHA-256 checksums
sha256sum "${AAR}" "${ARM64_SO}" "${ARMV7_SO}" > "${SUM_FILE}"
cat "${SUM_FILE}"
sha256sum -c "${SUM_FILE}"

echo "=== Native artifact verification PASSED ==="
