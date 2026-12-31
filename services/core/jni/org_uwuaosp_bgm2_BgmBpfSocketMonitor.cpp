/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "UwuBgm2Bpf"

#include <errno.h>
#include <jni.h>
#include <linux/bpf.h>
#include <nativehelper/JNIHelp.h>
#include <poll.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <utils/Log.h>

#include <atomic>
#include <mutex>

namespace android {
namespace {

constexpr const char* kFrozenMapPath = "/sys/fs/bpf/net_shared/map_netd_uwu_bgm_frozen_uids";
constexpr const char* kRingBufMapPath = "/sys/fs/bpf/net_shared/map_netd_uwu_bgm_wake_ringbuf";

constexpr uint32_t kRingBufBusyBit = (1U << 31);
constexpr uint32_t kRingBufDiscardBit = (1U << 30);
constexpr uint32_t kRingBufHeaderSize = 8;

std::mutex gMutex;
int gFrozenMapFd = -1;
int gRingBufFd = -1;
void* gConsumerPage = MAP_FAILED;
void* gProducerArea = MAP_FAILED;
size_t gPageSize = 4096;
size_t gDataSize = 4096;
size_t gMask = 4095;

int sysBpf(int cmd, union bpf_attr* attr) {
    return static_cast<int>(syscall(__NR_bpf, cmd, attr, sizeof(*attr)));
}

int bpfObjGet(const char* path) {
    union bpf_attr attr;
    memset(&attr, 0, sizeof(attr));
    attr.pathname = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(path));
    return sysBpf(BPF_OBJ_GET, &attr);
}

void closeLocked() {
    if (gProducerArea != MAP_FAILED) {
        munmap(gProducerArea, gPageSize + 2 * gDataSize);
        gProducerArea = MAP_FAILED;
    }
    if (gConsumerPage != MAP_FAILED) {
        munmap(gConsumerPage, gPageSize);
        gConsumerPage = MAP_FAILED;
    }
    if (gRingBufFd >= 0) {
        close(gRingBufFd);
        gRingBufFd = -1;
    }
    if (gFrozenMapFd >= 0) {
        close(gFrozenMapFd);
        gFrozenMapFd = -1;
    }
}

int popOneUidFromRingBufLocked() {
    if (gConsumerPage == MAP_FAILED || gProducerArea == MAP_FAILED) {
        return -2;
    }
    auto* consPosPtr = reinterpret_cast<std::atomic<unsigned long>*>(gConsumerPage);
    auto* prodPosPtr = reinterpret_cast<std::atomic<unsigned long>*>(gProducerArea);
    auto* dataBase = reinterpret_cast<const uint8_t*>(gProducerArea) + gPageSize;

    unsigned long consPos = consPosPtr->load(std::memory_order_relaxed);
    unsigned long prodPos = prodPosPtr->load(std::memory_order_acquire);

    while (consPos < prodPos) {
        const size_t offset = consPos & gMask;
        const auto* lenPtr = reinterpret_cast<const std::atomic<uint32_t>*>(dataBase + offset);
        const uint32_t len = lenPtr->load(std::memory_order_acquire);
        if (len & kRingBufBusyBit) {
            return 0;
        }
        const uint32_t payloadLen = len & ~(kRingBufBusyBit | kRingBufDiscardBit);
        const size_t recordSize = ((payloadLen + kRingBufHeaderSize + 7U) & ~7U);
        uint32_t uid = 0;
        const bool valid = !(len & kRingBufDiscardBit) && payloadLen >= sizeof(uint32_t);
        if (valid) {
            memcpy(&uid, dataBase + offset + kRingBufHeaderSize, sizeof(uint32_t));
        }
        consPos += recordSize;
        consPosPtr->store(consPos, std::memory_order_release);
        if (valid && uid >= 10000) {
            return static_cast<int>(uid);
        }
        prodPos = prodPosPtr->load(std::memory_order_acquire);
    }
    return 0;
}

jboolean nativeInit(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex);
    closeLocked();

    const int frozenFd = bpfObjGet(kFrozenMapPath);
    if (frozenFd < 0) {
        ALOGI("BPF frozen map unavailable at %s: %s", kFrozenMapPath, strerror(errno));
        return JNI_FALSE;
    }
    const int ringFd = bpfObjGet(kRingBufMapPath);
    if (ringFd < 0) {
        ALOGI("BPF wake ringbuf unavailable at %s: %s", kRingBufMapPath, strerror(errno));
        close(frozenFd);
        return JNI_FALSE;
    }

    const size_t pageSize = static_cast<size_t>(sysconf(_SC_PAGESIZE));
    struct bpf_map_info info;
    memset(&info, 0, sizeof(info));
    union bpf_attr infoAttr;
    memset(&infoAttr, 0, sizeof(infoAttr));
    infoAttr.info.bpf_fd = static_cast<uint32_t>(ringFd);
    infoAttr.info.info_len = sizeof(info);
    infoAttr.info.info = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(&info));
    const size_t dataSize =
            (sysBpf(BPF_OBJ_GET_INFO_BY_FD, &infoAttr) == 0 && info.max_entries >= pageSize)
                    ? info.max_entries
                    : pageSize;

    void* consumerPage = mmap(nullptr, pageSize, PROT_READ | PROT_WRITE, MAP_SHARED, ringFd, 0);
    void* producerArea = mmap(nullptr, pageSize + 2 * dataSize, PROT_READ, MAP_SHARED, ringFd,
                              static_cast<off_t>(pageSize));
    if (consumerPage == MAP_FAILED || producerArea == MAP_FAILED) {
        ALOGW("mmap BPF wake ringbuf failed: %s", strerror(errno));
        if (producerArea != MAP_FAILED) munmap(producerArea, pageSize + 2 * dataSize);
        if (consumerPage != MAP_FAILED) munmap(consumerPage, pageSize);
        close(ringFd);
        close(frozenFd);
        return JNI_FALSE;
    }

    gFrozenMapFd = frozenFd;
    gRingBufFd = ringFd;
    gConsumerPage = consumerPage;
    gProducerArea = producerArea;
    gPageSize = pageSize;
    gDataSize = dataSize;
    gMask = dataSize - 1;
    ALOGI("Connected directly to NetBpfLoad maps (%s)", kRingBufMapPath);
    return JNI_TRUE;
}

void nativeSetUidFrozen(JNIEnv*, jclass, jint uid, jboolean frozen) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (gFrozenMapFd < 0 || uid < 10000) {
        return;
    }
    uint32_t key = static_cast<uint32_t>(uid);
    union bpf_attr attr;
    memset(&attr, 0, sizeof(attr));
    attr.map_fd = static_cast<uint32_t>(gFrozenMapFd);
    attr.key = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(&key));
    if (frozen) {
        uint8_t val = 1;
        attr.value = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(&val));
        attr.flags = BPF_ANY;
        (void)sysBpf(BPF_MAP_UPDATE_ELEM, &attr);
    } else {
        (void)sysBpf(BPF_MAP_DELETE_ELEM, &attr);
    }
}

jint nativePollNextUid(JNIEnv*, jclass, jint timeoutMs) {
    int ringFd = -1;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        const int pending = popOneUidFromRingBufLocked();
        if (pending != 0) {
            return static_cast<jint>(pending);
        }
        ringFd = gRingBufFd;
    }
    if (ringFd < 0) {
        return -2;
    }

    struct pollfd pfd;
    pfd.fd = ringFd;
    pfd.events = POLLIN;
    pfd.revents = 0;

    const int ret = poll(&pfd, 1, timeoutMs);
    if (ret < 0) {
        return errno == EINTR ? 0 : -2;
    }
    if (ret == 0) {
        return 0;
    }
    if (pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) {
        return -2;
    }

    std::lock_guard<std::mutex> lock(gMutex);
    return static_cast<jint>(popOneUidFromRingBufLocked());
}

void nativeClose(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex);
    closeLocked();
}

const JNINativeMethod gMethods[] = {
        {"nativeInit", "()Z", reinterpret_cast<void*>(nativeInit)},
        {"nativeSetUidFrozen", "(IZ)V", reinterpret_cast<void*>(nativeSetUidFrozen)},
        {"nativePollNextUid", "(I)I", reinterpret_cast<void*>(nativePollNextUid)},
        {"nativeClose", "()V", reinterpret_cast<void*>(nativeClose)},
};

}  // namespace

int register_org_uwuaosp_bgm2_BgmBpfSocketMonitor(JNIEnv* env) {
    jclass clazz = env->FindClass("org/uwuaosp/bgm2/BgmBpfSocketMonitor");
    if (clazz == nullptr) {
        env->ExceptionClear();
        ALOGW("org.uwuaosp.bgm2.BgmBpfSocketMonitor class not found; skipping JNI registration");
        return 0;
    }
    env->DeleteLocalRef(clazz);
    return jniRegisterNativeMethods(env, "org/uwuaosp/bgm2/BgmBpfSocketMonitor",
                                    gMethods, NELEM(gMethods));
}

}  // namespace android
