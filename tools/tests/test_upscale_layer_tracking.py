import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
LAYER = ROOT / "tools/upscale/layer"

HARNESS = r"""
#define _GNU_SOURCE
#include <assert.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define DD_UPSCALE_NO_ANDROID 1
#include "fsr4_layer.c"

static pthread_mutex_t *watched_track_mu;
static unsigned g_mu_count;
static unsigned track_mu_count;
static int watch_locks;

int __real_pthread_mutex_lock(pthread_mutex_t *m);
int __wrap_pthread_mutex_lock(pthread_mutex_t *m) {
    if (__atomic_load_n(&watch_locks, __ATOMIC_ACQUIRE)) {
        if (m == &g_mu) __atomic_add_fetch(&g_mu_count, 1u, __ATOMIC_RELAXED);
        if (m == watched_track_mu) __atomic_add_fetch(&track_mu_count, 1u, __ATOMIC_RELAXED);
    }
    return __real_pthread_mutex_lock(m);
}

// Stubs for pipeline / retire so fsr4_layer.c runs standalone without a Vulkan driver.
static int dispatch_calls;
static int forget_calls;
WlRetire *wl_retire_create(const WlRetireDispatch *vk) { (void)vk; return (WlRetire *)0x1; }
void wl_retire_destroy(WlRetire *r) { (void)r; }
void wl_retire_flush(WlRetire *r) { (void)r; }
void wl_retire_poll(WlRetire *r) { (void)r; }
WlRetireToken wl_retire_mark(WlRetire *r, VkCommandBuffer cb) { (void)r; (void)cb; return 1; }
int wl_retire_done(WlRetire *r, WlRetireToken tok) { (void)r; (void)tok; return 1; }
void wl_retire_watch(WlRetire *r, WlRetireToken tok, WlRetireWatch *w) { (void)r; (void)tok; (void)w; }
void wl_retire_on_allocate(WlRetire *r, VkCommandPool p, VkCommandBufferLevel l, uint32_t n, const VkCommandBuffer *cbs) { (void)r;(void)p;(void)l;(void)n;(void)cbs; }
void wl_retire_on_begin(WlRetire *r, VkCommandBuffer cb, VkCommandBufferUsageFlags f) { (void)r;(void)cb;(void)f; }
void wl_retire_on_reset(WlRetire *r, VkCommandBuffer cb) { (void)r;(void)cb; }
void wl_retire_on_free(WlRetire *r, uint32_t n, const VkCommandBuffer *cbs) { (void)r;(void)n;(void)cbs; }
void wl_retire_on_pool_reset(WlRetire *r, VkCommandPool p) { (void)r;(void)p; }
void wl_retire_on_pool_destroy(WlRetire *r, VkCommandPool p) { (void)r;(void)p; }
void wl_retire_submit_prepare(WlRetire *r, uint32_t n, const VkSubmitInfo *s, WlRetireSubmit *out) { (void)r;(void)n;(void)s;(void)out; }
void wl_retire_submit2_prepare(WlRetire *r, uint32_t n, const VkSubmitInfo2 *s, WlRetireSubmit *out) { (void)r;(void)n;(void)s;(void)out; }
void wl_retire_submit_done(WlRetire *r, VkQueue q, WlRetireSubmit *s, VkResult res) { (void)r;(void)q;(void)s;(void)res; }
WlFsr4Pipeline *wl_fsr4_pipe_create(const WlVkDispatch *vk) { (void)vk; return (WlFsr4Pipeline *)0x2; }
void wl_fsr4_pipe_destroy(WlFsr4Pipeline *p) { (void)p; }
void wl_fsr4_pipe_release_sync_events(WlFsr4Pipeline *p) { (void)p; }
uint64_t wl_fsr4_pipe_caps(const WlFsr4Pipeline *p) { (void)p; return 0x1234ULL; }
void wl_fsr4_pipe_diag(const WlFsr4Pipeline *p, const char **a, const char **b) { (void)p; *a = "off"; *b = "off"; }
void wl_fsr4_pipe_forget_image(WlFsr4Pipeline *p, VkImage img) { (void)p; (void)img; __atomic_add_fetch(&forget_calls, 1, __ATOMIC_RELAXED); }
void wl_fsr4_pipe_record_present(WlFsr4Pipeline *p, int64_t dt) { (void)p; (void)dt; }
int wl_fsr4_pipe_dispatch(WlFsr4Pipeline *p, VkCommandBuffer cb, const WlFsr4FrameDesc *f, const WlFsrDispatchConfig *c, WlFsrDispatchResult *r) {
    (void)p; (void)cb; (void)f; (void)c;
    dispatch_calls++;
    r->backend_tag = "mock";
    r->reason = "ok";
    r->dispatches = (uint64_t)dispatch_calls;
    return 1;
}

static uint64_t next_handle = 0x10000ULL;
static VkImage forced_img;
static int cmd_update_forwarded;
static WlFsr4Mailbox fake_mbox;
static VkDeviceMemory fake_mbox_mem;

static VkResult VKAPI_CALL mock_create_buf(VkDevice dev, const VkBufferCreateInfo *ci, const VkAllocationCallbacks *a, VkBuffer *out) {
    (void)dev; (void)ci; (void)a;
    *out = (VkBuffer)(uintptr_t)__atomic_add_fetch(&next_handle, 16ULL, __ATOMIC_RELAXED);
    return VK_SUCCESS;
}
static void VKAPI_CALL mock_destroy_buf(VkDevice dev, VkBuffer b, const VkAllocationCallbacks *a) { (void)dev; (void)b; (void)a; }
static VkResult VKAPI_CALL mock_bind_buf(VkDevice dev, VkBuffer b, VkDeviceMemory m, VkDeviceSize o) { (void)dev; (void)b; (void)m; (void)o; return VK_SUCCESS; }
static VkResult VKAPI_CALL mock_map_mem(VkDevice dev, VkDeviceMemory m, VkDeviceSize o, VkDeviceSize s, VkMemoryMapFlags f, void **p) {
    (void)dev; (void)o; (void)s; (void)f;
    *p = (m == fake_mbox_mem) ? (void *)&fake_mbox : (void *)(uintptr_t)m;
    return VK_SUCCESS;
}
static void VKAPI_CALL mock_unmap_mem(VkDevice dev, VkDeviceMemory m) { (void)dev; (void)m; }
static VkResult VKAPI_CALL mock_create_img(VkDevice dev, const VkImageCreateInfo *ci, const VkAllocationCallbacks *a, VkImage *out) {
    (void)dev; (void)ci; (void)a;
    if (forced_img != VK_NULL_HANDLE) {
        *out = forced_img;
        forced_img = VK_NULL_HANDLE;
    } else {
        *out = (VkImage)(uintptr_t)__atomic_add_fetch(&next_handle, 16ULL, __ATOMIC_RELAXED);
    }
    return VK_SUCCESS;
}
static void VKAPI_CALL mock_destroy_img(VkDevice dev, VkImage im, const VkAllocationCallbacks *a) { (void)dev; (void)im; (void)a; }
static void VKAPI_CALL mock_cmd_update(VkCommandBuffer cb, VkBuffer b, VkDeviceSize o, VkDeviceSize s, const void *d) {
    (void)cb; (void)b; (void)o; (void)s; (void)d;
    __atomic_add_fetch(&cmd_update_forwarded, 1, __ATOMIC_RELAXED);
}

static void *dispatch_tag = (void *)0xfeedfaceULL;
static VkDevice test_dev;
static VkCommandBuffer test_cb;

static void *stress_worker(void *arg) {
    int id = *(int *)arg;
    VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = 2048,
                               .usage = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT };
    VkImageCreateInfo ici = { .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .format = VK_FORMAT_R16G16B16A16_SFLOAT,
                              .extent = {(uint32_t)(640 + id), 360, 1}, .usage = VK_IMAGE_USAGE_SAMPLED_BIT };
    uint32_t data[4] = {1, 2, 3, 4};
    for (int i = 0; i < 400; i++) {
        VkBuffer b = VK_NULL_HANDLE;
        VkDeviceMemory m = (VkDeviceMemory)(uintptr_t)(0x40000000ULL + (uint64_t)(id * 1024 + i) * 32ULL);
        void *ptr = NULL;
        assert(hook_vkCreateBuffer(test_dev, &bci, NULL, &b) == VK_SUCCESS);
        assert(hook_vkBindBufferMemory(test_dev, b, m, 0) == VK_SUCCESS);
        assert(hook_vkMapMemory(test_dev, m, 0, 2048, 0, &ptr) == VK_SUCCESS);
        hook_vkCmdUpdateBuffer(test_cb, b, 0, sizeof(data), data);
        hook_vkUnmapMemory(test_dev, m);
        hook_vkDestroyBuffer(test_dev, b, NULL);

        VkImage im = VK_NULL_HANDLE;
        assert(hook_vkCreateImage(test_dev, &ici, NULL, &im) == VK_SUCCESS);
        VkFormat fmt = VK_FORMAT_UNDEFINED;
        uint32_t w = 0, h = 0;
        VkImageUsageFlags u = 0;
        assert(wl_fsr4_lookup_image_info(test_dev, im, &fmt, &w, &h, &u) == 1);
        assert(fmt == VK_FORMAT_R16G16B16A16_SFLOAT && w == (uint32_t)(640 + id) && h == 360);
        hook_vkDestroyImage(test_dev, im, NULL);
    }
    return NULL;
}

int main(void) {
    test_dev = (VkDevice)&dispatch_tag;
    test_cb  = (VkCommandBuffer)&dispatch_tag;

    DevCtx *d = calloc(1, sizeof *d);
    assert(d != NULL);
    d->key = dispatch_key(test_dev);
    d->device = test_dev;
    d->pipe = (WlFsr4Pipeline *)0x2;
    d->CreateBuffer = mock_create_buf;
    d->DestroyBuffer = mock_destroy_buf;
    d->BindBufferMemory = mock_bind_buf;
    d->MapMemory = mock_map_mem;
    d->UnmapMemory = mock_unmap_mem;
    d->CreateImage = mock_create_img;
    d->DestroyImage = mock_destroy_img;
    d->CmdUpdateBuffer = mock_cmd_update;
    pthread_mutex_init(&d->track_mu, NULL);
    d->track_mu_init = 1;
    d->imgs = calloc(IMG_HASH_CAP, sizeof *d->imgs);
    assert(d->imgs != NULL);
    assert(register_device(d));
    watched_track_mu = &d->track_mu;

    // 1. Image hash table: fill to MAX_TRACK_IMG including wrap-around hash collisions at slot IMG_HASH_MASK.
    VkImage wrap_imgs[6];
    int nwrap = 0;
    for (uint64_t h = 0x200000ULL; nwrap < 6; h += 16ULL) {
        VkImage cand = (VkImage)(uintptr_t)h;
        if (img_hash_slot(cand) == IMG_HASH_MASK) wrap_imgs[nwrap++] = cand;
    }
    VkImageCreateInfo ici = { .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .format = VK_FORMAT_R8G8B8A8_UNORM,
                              .extent = {1920, 1080, 1}, .usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT };
    for (int i = 0; i < 6; i++) {
        forced_img = wrap_imgs[i];
        ici.extent.width = (uint32_t)(1000 + i);
        VkImage got = VK_NULL_HANDLE;
        assert(hook_vkCreateImage(test_dev, &ici, NULL, &got) == VK_SUCCESS && got == wrap_imgs[i]);
    }
    // Delete slots 0 and 2 in the wrap-around collision cluster and verify backward-shift preserves 1, 3, 4, 5.
    hook_vkDestroyImage(test_dev, wrap_imgs[0], NULL);
    hook_vkDestroyImage(test_dev, wrap_imgs[2], NULL);
    assert(wl_fsr4_lookup_image_info(test_dev, wrap_imgs[0], NULL, NULL, NULL, NULL) == 0);
    assert(wl_fsr4_lookup_image_info(test_dev, wrap_imgs[2], NULL, NULL, NULL, NULL) == 0);
    for (int i = 0; i < 6; i++) {
        if (i == 0 || i == 2) continue;
        uint32_t w = 0;
        assert(wl_fsr4_lookup_image_info(test_dev, wrap_imgs[i], NULL, &w, NULL, NULL) == 1);
        assert(w == (uint32_t)(1000 + i));
    }
    for (int i = 0; i < 6; i++) {
        if (i != 0 && i != 2) hook_vkDestroyImage(test_dev, wrap_imgs[i], NULL);
    }
    assert(d->img_count == 0);

    // Fill to MAX_TRACK_IMG, test cap, duplicate handle overwrite, half delete, refill.
    VkImage *all = calloc(MAX_TRACK_IMG, sizeof *all);
    assert(all != NULL);
    for (uint32_t i = 0; i < MAX_TRACK_IMG; i++) {
        ici.extent.width = 100u + i;
        assert(hook_vkCreateImage(test_dev, &ici, NULL, &all[i]) == VK_SUCCESS);
    }
    assert(d->img_count == MAX_TRACK_IMG);
    // Over-capacity insert is safely ignored without corrupting existing entries.
    VkImage extra = VK_NULL_HANDLE;
    assert(hook_vkCreateImage(test_dev, &ici, NULL, &extra) == VK_SUCCESS);
    assert(d->img_count == MAX_TRACK_IMG);
    assert(wl_fsr4_lookup_image_info(test_dev, extra, NULL, NULL, NULL, NULL) == 0);
    // Reusing an existing handle updates metadata in place.
    forced_img = all[7];
    ici.extent.width = 4321u;
    VkImage reused = VK_NULL_HANDLE;
    assert(hook_vkCreateImage(test_dev, &ici, NULL, &reused) == VK_SUCCESS && reused == all[7]);
    uint32_t got_w = 0;
    assert(wl_fsr4_lookup_image_info(test_dev, all[7], NULL, &got_w, NULL, NULL) == 1 && got_w == 4321u);
    assert(d->img_count == MAX_TRACK_IMG);
    for (uint32_t i = 0; i < MAX_TRACK_IMG; i += 2) hook_vkDestroyImage(test_dev, all[i], NULL);
    assert(d->img_count == MAX_TRACK_IMG / 2);
    for (uint32_t i = 0; i < MAX_TRACK_IMG; i++) {
        int found = wl_fsr4_lookup_image_info(test_dev, all[i], NULL, &got_w, NULL, NULL);
        assert(found == (int)(i & 1u));
        if (found) assert(got_w == (i == 7 ? 4321u : 100u + i));
    }
    for (uint32_t i = 1; i < MAX_TRACK_IMG; i += 2) hook_vkDestroyImage(test_dev, all[i], NULL);
    assert(d->img_count == 0);
    free(all);

    // 2. Seam early-map-then-bind + HELLO + DOORBELL + lock-free non-seam fast paths.
    memset(&fake_mbox, 0, sizeof fake_mbox);
    fake_mbox.magic = WLFSR4_MAILBOX_MAGIC;
    fake_mbox.version = WLFSR4_PROTO_VERSION_REFUSAL;
    fake_mbox_mem = (VkDeviceMemory)(uintptr_t)0x99000000ULL;

    VkBuffer mbox_buf = VK_NULL_HANDLE, mark_buf = VK_NULL_HANDLE;
    VkBufferCreateInfo mci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = WLFSR4_MAILBOX_BYTES,
                               .usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT };
    VkBufferCreateInfo kci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = WLFSR4_MARKER_BYTES,
                               .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT };
    assert(hook_vkCreateBuffer(test_dev, &mci, NULL, &mbox_buf) == VK_SUCCESS);
    assert(hook_vkCreateBuffer(test_dev, &kci, NULL, &mark_buf) == VK_SUCCESS);
    void *mapped_ptr = NULL;
    // Map before bind (early map path).
    assert(hook_vkMapMemory(test_dev, fake_mbox_mem, 0, WLFSR4_MAILBOX_BYTES, 0, &mapped_ptr) == VK_SUCCESS);
    assert(mapped_ptr == &fake_mbox);
    assert(hook_vkBindBufferMemory(test_dev, mbox_buf, fake_mbox_mem, 0) == VK_SUCCESS);

    WlFsr4DoorbellPayload hello = { .magic = WLFSR4_HELLO_MAGIC, .seq = 7 };
    int before_fwd = cmd_update_forwarded;
    hook_vkCmdUpdateBuffer(test_cb, mark_buf, 0, sizeof hello, &hello);
    assert(cmd_update_forwarded == before_fwd);
    assert((fake_mbox.ack & WLFSR4_ACK_SEQ_MASK) == 7 && (fake_mbox.ack & WLFSR4_ACK_WORK_BIT) != 0);
    assert(fake_mbox.layer_caps == 0x1234ULL);

    WlFsr4DoorbellPayload bell = { .magic = WLFSR4_DOORBELL_MAGIC, .seq = 8 };
    fake_mbox.slots[8 % WLFSR4_SLOTS].seq = 8;
    hook_vkCmdUpdateBuffer(test_cb, mark_buf, 0, sizeof bell, &bell);
    assert(dispatch_calls == 1);
    assert((fake_mbox.ack & WLFSR4_ACK_SEQ_MASK) == 8 && (fake_mbox.ack & WLFSR4_ACK_WORK_BIT) != 0);

    // 3. Verify zero global g_mu locks and lock-free fast paths for ordinary game calls while upscaler is active.
    g_mu_count = 0;
    track_mu_count = 0;
    __atomic_store_n(&watch_locks, 1, __ATOMIC_RELEASE);
    uint32_t ordinary[8] = {0x11, 0x22, 0x33, 0x44};
    for (int i = 0; i < 1000; i++)
        hook_vkCmdUpdateBuffer(test_cb, (VkBuffer)(uintptr_t)0x300000ULL, 0, sizeof ordinary, ordinary);
    assert(g_mu_count == 0);
    assert(track_mu_count == 0);
    assert(cmd_update_forwarded == before_fwd + 1000);

    VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = 4096,
                               .usage = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT };
    for (int i = 0; i < 1000; i++) {
        VkBuffer b = VK_NULL_HANDLE;
        VkDeviceMemory m = (VkDeviceMemory)(uintptr_t)(0x50000000ULL + (uint64_t)i * 64ULL);
        void *p = NULL;
        assert(hook_vkCreateBuffer(test_dev, &bci, NULL, &b) == VK_SUCCESS);
        assert(hook_vkBindBufferMemory(test_dev, b, m, 0) == VK_SUCCESS);
        assert(hook_vkMapMemory(test_dev, m, 0, 4096, 0, &p) == VK_SUCCESS);
        hook_vkUnmapMemory(test_dev, m);
        hook_vkDestroyBuffer(test_dev, b, NULL);
    }
    assert(g_mu_count == 0);
    // Out of 5,000 non-seam buffer/memory calls, Bloom filter skips track_mu on >95% of them.
    assert(track_mu_count < 250u);

    // 4. Multi-threaded concurrency stress across buffer/image/update hooks with zero g_mu locks.
    g_mu_count = 0;
    pthread_t workers[4];
    int ids[4] = {0, 1, 2, 3};
    for (int i = 0; i < 4; i++) assert(pthread_create(&workers[i], NULL, stress_worker, &ids[i]) == 0);
    for (int i = 0; i < 4; i++) assert(pthread_join(workers[i], NULL) == 0);
    assert(g_mu_count == 0);
    __atomic_store_n(&watch_locks, 0, __ATOMIC_RELEASE);

    // 5. Unmap + destroy seam buffers: subsequent doorbell passes through cleanly.
    hook_vkUnmapMemory(test_dev, fake_mbox_mem);
    hook_vkDestroyBuffer(test_dev, mark_buf, NULL);
    hook_vkDestroyBuffer(test_dev, mbox_buf, NULL);
    assert(d->nbufs == 0 && d->seam_buf_mask == 0 && d->seam_mem_mask == 0);
    before_fwd = cmd_update_forwarded;
    hook_vkCmdUpdateBuffer(test_cb, mark_buf, 0, sizeof bell, &bell);
    assert(cmd_update_forwarded == before_fwd + 1);

    // Clean device teardown via hook_vkDestroyDevice.
    hook_vkDestroyDevice(test_dev, NULL);
    puts("upscale layer tracking tests passed");
    return 0;
}
"""


class UpscaleLayerTrackingTest(unittest.TestCase):
    def test_lockfree_hotpaths_and_image_hash_table(self):
        if sys.platform != "linux" or not shutil.which("cc"):
            self.skipTest("Linux host compiler required")
        headers = os.environ.get("VULKAN_HEADERS_DIR")
        if headers:
            vk = Path(headers)
        else:
            vk = next((ROOT / "external/MaliBridge/third_party").glob("Vulkan-Headers-1.4.*"), None)
            if not vk:
                self.skipTest("initialize MaliBridge or set VULKAN_HEADERS_DIR to a Vulkan-Headers checkout")
        cc = shutil.which("cc")
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "tracking.c"
            src.write_text(HARNESS)
            exe = Path(tmp) / "tracking"
            base_cmd = [
                cc, "-std=gnu11", "-O2", "-Wall", "-Wextra", "-Wno-unused-function",
                "-Wno-missing-field-initializers", "-UNDEBUG", "-pthread",
                "-Wl,--wrap=pthread_mutex_lock",
                "-I", str(vk / "include"), "-I", str(LAYER),
                str(src), "-ldl", "-lm",
            ]
            subprocess.run([*base_cmd, "-o", str(exe)], check=True)
            ran = subprocess.run([str(exe)], capture_output=True, text=True, timeout=15)
            self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
            self.assertIn("upscale layer tracking tests passed", ran.stdout)

            probe_src = Path(tmp) / "probe.c"
            probe_exe = Path(tmp) / "probe"
            probe_src.write_text("int main(void) { return 0; }\n")
            san_flags = ["-fsanitize=address,undefined", "-fno-sanitize-recover=undefined"]
            if subprocess.run([cc, *san_flags, str(probe_src), "-o", str(probe_exe)], capture_output=True).returncode == 0:
                san_exe = Path(tmp) / "tracking_san"
                subprocess.run([*base_cmd, *san_flags, "-o", str(san_exe)], check=True)
                san_ran = subprocess.run([str(san_exe)], capture_output=True, text=True, timeout=20)
                self.assertEqual(san_ran.returncode, 0, san_ran.stdout + san_ran.stderr)


if __name__ == "__main__":
    unittest.main()
