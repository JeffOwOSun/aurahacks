# AuraHacks v4.0 Unified On-Device Patcher Makefile
# Builds:
#   - Host binary    : $(OUT_DIR)/aurahacks-patcher-host
#   - Android ARM64  : $(OUT_DIR)/aurahacks-patcher

OUT_DIR ?= /tmp/v4_build

SRCS := main.c sf_patcher.c dpin_patcher.c hz_patcher.c ota_boot.c
HDRS := patcher.h ../spaceflinger_mods/sf_pic_manifest.h

HOST_BIN    := $(OUT_DIR)/aurahacks-patcher-host
ANDROID_BIN := $(OUT_DIR)/aurahacks-patcher

UNAME_S := $(shell uname -s)
HOST_CC ?= cc
HOST_CFLAGS := -std=c11 -O3 -Wall -Wextra -Werror -I.

ifeq ($(UNAME_S),Darwin)
  MAC_SDK := $(shell xcrun --show-sdk-path 2>/dev/null)
  ifneq ($(MAC_SDK),)
    HOST_CFLAGS += -isysroot $(MAC_SDK)
  endif
endif

# Auto-detect Android NDK aarch64-linux-android34-clang (zero hardcoded user paths)
NDK_CLANG ?= $(shell \
  for base in \
    "$${ANDROID_NDK_HOME:-}" \
    "$${ANDROID_NDK_ROOT:-}" \
    "$${ANDROID_HOME:-}/ndk/"* \
    "$${ANDROID_SDK_ROOT:-}/ndk/"* \
    /opt/homebrew/share/android-commandlinetools/ndk/* \
    "$$HOME/Library/Android/sdk/ndk/"* \
    "$$HOME/Android/Sdk/ndk/"*; do \
    for c in "$$base"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang; do \
      if [ -x "$$c" ]; then echo "$$c"; exit 0; fi; \
    done; \
  done)

ANDROID_CFLAGS := -std=c11 -O3 -march=armv8-a+crypto -Wall -Wextra -Werror -I.

.PHONY: all host android test clean

all: host android

host: $(HOST_BIN)

android: $(ANDROID_BIN)

$(HOST_BIN): $(SRCS) $(HDRS)
	@mkdir -p $(OUT_DIR)
	$(HOST_CC) $(HOST_CFLAGS) $(SRCS) -lm -o $@
	@ls -lh $@

$(ANDROID_BIN): $(SRCS) $(HDRS)
	@if [ -z "$(NDK_CLANG)" ] || [ ! -x "$(NDK_CLANG)" ]; then \
		echo "ERROR: Android NDK aarch64-linux-android34-clang not found. Set ANDROID_NDK_HOME or NDK_CLANG." >&2; \
		exit 1; \
	fi
	@mkdir -p $(OUT_DIR)
	"$(NDK_CLANG)" $(ANDROID_CFLAGS) $(SRCS) -lm -o $@
	@ls -lh $@

test: host
	$(HOST_CC) $(HOST_CFLAGS) test_dpin_hz.c dpin_patcher.c hz_patcher.c -lm -o $(OUT_DIR)/test_dpin_hz && $(OUT_DIR)/test_dpin_hz
	$(HOST_CC) $(HOST_CFLAGS) test_ota_boot.c ota_boot.c -lm -o $(OUT_DIR)/test_ota_boot && $(OUT_DIR)/test_ota_boot
	./test_sf_patcher_c.sh

clean:
	rm -f $(HOST_BIN) $(ANDROID_BIN)
