from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
RELAY = Path(__file__).resolve().parents[1] / "snapshot/wlrelay"

PROGRAM = r"""
#define _GNU_SOURCE
#include <sys/socket.h>
#include <unistd.h>
static ssize_t test_readlink(const char *, char *, size_t);
static int test_connect(int, const struct sockaddr *, socklen_t);
#define readlink test_readlink
#define connect test_connect
#define main relay_main
#include "wlrelay.c"
#undef main
#include <assert.h>
#include <sys/mman.h>

const struct wlp_iface *wlp_find(const char *name) { return NULL; }

static int broker = -1, compositor = -1, replacement, plain, fail;
static uint64_t identity(int fd) {
  struct stat st;
  assert(fstat(fd, &st) == 0);
  return dmabuf_identity(st.st_ino);
}

static ssize_t test_readlink(const char *path, char *buf, size_t size) {
  int fd;
  assert(sscanf(path, "/proc/self/fd/%d", &fd) == 1);
  const char *name = identity(fd) == identity(plain) ? "/memfd:plain" : "/dmabuf:test";
  assert(size >= strlen(name));
  memcpy(buf, name, strlen(name));
  return strlen(name);
}

static int test_connect(int fd, const struct sockaddr *addr, socklen_t len) {
  int pair[2];
  assert(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0);
  assert(dup2(pair[0], fd) == fd);
  close(pair[0]);
  if (((const struct sockaddr_un *)addr)->sun_path[0]) {
    compositor = pair[1];
    uint32_t done[] = {2, 12u << 16, 0};
    if (fail) assert(shutdown(compositor, SHUT_WR) == 0);
    else assert(write(compositor, done, sizeof(done)) == sizeof(done));
  } else {
    assert(broker == -1);
    broker = pair[1];
    struct side peer = {.fd = broker};
    uint32_t reply[] = {1, 0, 0, 0};
    side_queue(&peer, reply, 4, &replacement, 1);
    assert(side_flush(&peer) == 0);
    side_drop_output(&peer);
  }
  return 0;
}

static void attempt(struct conn *k, struct rec *r, int before, int after, int reject) {
  replacement = after;
  fail = reject;
  assert(replay(k) == (reject ? -1 : 0));
  struct { uint32_t op, pad; uint64_t ino; } query;
  assert(read(broker, &query, sizeof(query)) == sizeof(query));
  assert(query.op == 2 && query.ino == identity(before));
  close(broker);
  broker = -1;
  close(compositor);
  assert(identity(r->fds[0]) == identity(after));
  assert(r->inos[0] == identity(reject ? before : after));
  assert(!r->inos[1] && identity(r->fds[1]) == identity(plain));
}

static void reconnect(struct conn *k, struct rec *r, int live) {
  assert(replay(k) == 0);
  assert(broker == -1);
  assert(r->inos[0] == identity(live) && identity(r->fds[0]) == identity(live));
  char control[CMSG_SPACE(2 * sizeof(int))];
  uint32_t words[2];
  struct iovec iov = {words, sizeof(words)};
  struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof(control)};
  assert(recvmsg(compositor, &msg, MSG_DONTWAIT) == sizeof(words));
  struct cmsghdr *c = CMSG_FIRSTHDR(&msg);
  assert(c && c->cmsg_type == SCM_RIGHTS && c->cmsg_len == CMSG_LEN(2 * sizeof(int)));
  int fds[2];
  memcpy(fds, CMSG_DATA(c), sizeof(fds));
  assert(identity(fds[0]) == identity(live) && identity(fds[1]) == identity(plain));
  close(fds[0]);
  close(fds[1]);
  close(compositor);
}

int main(void) {
  int first = memfd_create("first", 0), second = memfd_create("second", 0), third = memfd_create("third", 0);
  plain = memfd_create("plain", 0);
  assert(first >= 0 && second >= 0 && third >= 0 && plain >= 0);
  upstream_path = "/test";
  struct conn *k = xcalloc(1, sizeof(*k));
  k->s.fd = k->c.fd = -1;
  k->s.incap = 65536;
  k->s.in = xcalloc(1, k->s.incap);
  k->head.next = k->head.prev = &k->head;
  struct wlp_msg request = {.sig = "hh"};
  struct wlp_iface iface = {.req = &request, .nreq = 1};
  struct obj *target = obj_new(k, 1, &iface, 1, NULL);
  uint32_t words[] = {1, 8u << 16};
  int fds[] = {first, plain};
  struct rec *r = rec_add(k, target, 0, 'a', words, 2, fds, 2);
  // A checkpoint replaces non-reopenable dma-buf descriptors with placeholders.
  assert(dup2(plain, r->fds[0]) == r->fds[0]);
  attempt(k, r, first, second, 1);
  attempt(k, r, first, second, 0);
  reconnect(k, r, second);
  assert(dup2(plain, r->fds[0]) == r->fds[0]);
  attempt(k, r, second, third, 0);
  reconnect(k, r, third);
  conn_free(k);
  close(first);
  close(second);
  close(third);
  close(plain);
  return 0;
}
"""


DISPATCH_PROGRAM = r"""
#define _GNU_SOURCE
#include <assert.h>
#include <sys/socket.h>
#include <unistd.h>
#define main relay_main
#include "wlrelay.c"
#undef main

static void push_msg(struct side *sd, const uint32_t *w, size_t nwords) {
  size_t bytes = nwords * 4;
  if (sd->inlen + bytes > sd->incap) {
    sd->incap = (sd->inlen + bytes) * 2 + 4096;
    sd->in = realloc(sd->in, sd->incap);
  }
  memcpy(sd->in + sd->inlen, w, bytes);
  sd->inlen += bytes;
}

int main(void) {
  wlrelay_init_ifaces();
  assert(wlp_niface > 10);
  for (int i = 0; i < wlp_niface; i++) {
    assert(wlp_find(wlp_ifaces[i].name) == &wlp_ifaces[i]);
    if (i > 0) assert(strcmp(wlp_ifaces[i - 1].name, wlp_ifaces[i].name) < 0);
  }
  assert(wlp_find("not_a_real_wayland_interface") == NULL);
  assert(iface_wl_surface && op_surface_attach >= 0 && op_surface_commit >= 0);
  assert(iface_wl_buffer && op_buffer_release >= 0);
  assert(iface_feedback && op_feedback_presented >= 0);
  assert(iface_wl_registry && op_registry_global >= 0 && op_registry_global_remove >= 0);

  int cpair[2], spair[2];
  assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, cpair) == 0);
  assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, spair) == 0);

  struct conn *k = xcalloc(1, sizeof(*k));
  k->c.fd = cpair[0];
  k->s.fd = spair[0];
  k->head.next = k->head.prev = &k->head;
  k->generation = 1;
  obj_new(k, 1, iface_wl_display, 1, NULL);
  struct obj *surf = obj_new(k, 10, iface_wl_surface, 4, NULL);
  struct obj *buf1 = obj_new(k, 11, iface_wl_buffer, 1, NULL);
  struct obj *buf2 = obj_new(k, 12, iface_wl_buffer, 1, NULL);
  struct obj *reg = obj_new(k, 13, iface_wl_region, 1, NULL);

  // Repeat frame cycle: attach -> damage_buffer -> set_buffer_scale -> set_input_region -> frame -> commit,
  // plus server release + callback.done + delete_id, verifying spare chunk reuse and in-place setter updates.
  int op_scale = op_of(iface_wl_surface, 0, "set_buffer_scale");
  int op_damage = op_of(iface_wl_surface, 0, "damage_buffer");
  int op_frame = op_of(iface_wl_surface, 0, "frame");
  int op_input_region = op_of(iface_wl_surface, 0, "set_input_region");
  assert(op_scale >= 0 && op_damage >= 0 && op_frame >= 0 && op_input_region >= 0);

  uint32_t set_reg[3] = {10, (12u << 16) | (uint32_t)op_input_region, 13};
  push_msg(&k->c, set_reg, 3);
  dispatch(k, &k->c, 1);
  assert(reg->deps == 1);
  assert(side_flush(&k->s) == 0);
  uint8_t drain[512];
  assert(recv(spair[1], drain, sizeof(drain), MSG_DONTWAIT) == 12);

  for (int i = 0; i < 16; i++) {
    uint32_t cb_id = 100u + (uint32_t)i;
    uint32_t bid = (i & 1) ? 12u : 11u;
    uint32_t attach[5] = {10, (20u << 16) | (uint32_t)op_surface_attach, bid, (uint32_t)i, 0};
    uint32_t damage[6] = {10, (24u << 16) | (uint32_t)op_damage, 0, 0, 1280, 720};
    uint32_t scale[3] = {10, (12u << 16) | (uint32_t)op_scale, (uint32_t)(1 + (i & 1))};
    uint32_t frame[3] = {10, (12u << 16) | (uint32_t)op_frame, cb_id};
    uint32_t commit[2] = {10, (8u << 16) | (uint32_t)op_surface_commit};
    push_msg(&k->c, attach, 5);
    push_msg(&k->c, damage, 6);
    push_msg(&k->c, scale, 3);
    push_msg(&k->c, frame, 3);
    push_msg(&k->c, commit, 2);
    dispatch(k, &k->c, 1);
    assert(k->c.inlen == 0);
    assert(surf->attached == bid);
    assert(((i & 1) ? buf2 : buf1)->busy == 1);
    assert(side_flush(&k->s) == 0);
    assert(k->s.spare != NULL);

    ssize_t got = recv(spair[1], drain, sizeof(drain), MSG_DONTWAIT);
    assert(got == 20 + 24 + 12 + 12 + 8);

    uint32_t rel[2] = {bid, (8u << 16) | (uint32_t)op_buffer_release};
    uint32_t done[3] = {cb_id, (12u << 16) | 0u, (uint32_t)(1000 + i)};
    uint32_t del[3] = {1, (12u << 16) | 1u, cb_id};
    push_msg(&k->s, rel, 2);
    push_msg(&k->s, done, 3);
    push_msg(&k->s, del, 3);
    dispatch(k, &k->s, 0);
    assert(((i & 1) ? buf2 : buf1)->busy == 0);
    assert(obj_get(k, cb_id) == NULL);
    assert(side_flush(&k->c) == 0);
    assert(k->c.spare != NULL);
    got = recv(cpair[1], drain, sizeof(drain), MSG_DONTWAIT);
    assert(got == 8 + 12 + 12);
  }

  // Verify the latest setter values and replay list order (commit is last, scale updated in place).
  assert(k->head.prev->opcode == (uint16_t)op_surface_commit);
  int scale_recs = 0, attach_recs = 0;
  for (struct rec *r = surf->recs; r; r = r->onext) {
    if (r->opcode == (uint16_t)op_scale) {
      scale_recs++;
      assert(r->words[2] == 2);
    } else if (r->opcode == (uint16_t)op_surface_attach) {
      attach_recs++;
    }
  }
  assert(scale_recs == 1 && attach_recs == 2);
  // Updating the same input_region keeps its dep count at 1.
  push_msg(&k->c, set_reg, 3);
  dispatch(k, &k->c, 1);
  assert(reg->deps == 1);
  assert(side_flush(&k->s) == 0);
  assert(recv(spair[1], drain, sizeof(drain), MSG_DONTWAIT) == 12);

  // Oversized message (> 256-byte stack buffer) exercises heap fallback cleanly.
  uint32_t big[80] = {999, (uint32_t)((80u * 4u) << 16) | 0u};
  push_msg(&k->c, big, 80);
  dispatch(k, &k->c, 1);
  assert(side_flush(&k->s) == 0);
  uint8_t big_out[512];
  assert(recv(spair[1], big_out, sizeof(big_out), MSG_DONTWAIT) == 80 * 4);

  conn_free(k);
  close(cpair[1]);
  close(spair[1]);
  puts("wlrelay dispatch hotpath tests passed");
  return 0;
}
"""


class WlrelayBufferTest(unittest.TestCase):
    def test_only_successful_replay_advances_the_dma_buf_identity(self):
        if sys.platform != "linux" or not shutil.which("cc"):
            self.skipTest("Linux host compiler required")
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "buffers.c"
            source.write_text(PROGRAM)
            exe = source.with_suffix("")
            subprocess.run(["cc", "-O2", "-I", RELAY, source, "-o", exe], check=True)
            subprocess.run([exe], check=True, timeout=10)

    def test_dispatch_hotpath_and_binary_search_protocol_table(self):
        if sys.platform != "linux" or not shutil.which("cc"):
            self.skipTest("Linux host compiler required")
        cc = shutil.which("cc")
        protocols = [RELAY / "protocols/wayland.xml"] + sorted((ROOT / "app/src/main/cpp/waylandcomp/protocols").glob("*.xml"))
        with tempfile.TemporaryDirectory() as tmp:
            gen_c = Path(tmp) / "wlproto_gen.c"
            subprocess.run([sys.executable, str(RELAY / "gen.py"), str(gen_c), *[str(p) for p in protocols]], check=True)
            src = Path(tmp) / "dispatch.c"
            src.write_text(DISPATCH_PROGRAM)
            exe = Path(tmp) / "dispatch"
            subprocess.run([cc, "-O2", "-Wall", "-Wextra", "-Wno-unused-parameter", "-UNDEBUG",
                            "-I", str(RELAY), str(src), str(gen_c), "-o", str(exe)], check=True)
            ran = subprocess.run([str(exe)], capture_output=True, text=True, timeout=10)
            self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
            self.assertIn("wlrelay dispatch hotpath tests passed", ran.stdout)

            probe_src = Path(tmp) / "probe.c"
            probe_exe = Path(tmp) / "probe"
            probe_src.write_text("int main(void) { return 0; }\n")
            san_flags = ["-fsanitize=address,undefined", "-fno-sanitize-recover=undefined"]
            if subprocess.run([cc, *san_flags, str(probe_src), "-o", str(probe_exe)], capture_output=True).returncode == 0:
                san_exe = Path(tmp) / "dispatch_san"
                subprocess.run([cc, "-O2", "-Wall", "-Wextra", "-Wno-unused-parameter", "-UNDEBUG",
                                *san_flags, "-I", str(RELAY), str(src), str(gen_c), "-o", str(san_exe)], check=True)
                san_ran = subprocess.run([str(san_exe)], capture_output=True, text=True, timeout=10)
                self.assertEqual(san_ran.returncode, 0, san_ran.stdout + san_ran.stderr)
