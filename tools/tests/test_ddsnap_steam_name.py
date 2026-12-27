from pathlib import Path
import subprocess
import tempfile
import unittest

from tools.tests.test_usr2_preload import runner

TOOLS = Path(__file__).resolve().parents[1]

PROGRAM = r"""
#define main ddsnap_main
#include "ddsnap.c"
#undef main
#undef NDEBUG
#include <assert.h>
#include <netinet/in.h>

int dd_is_wineserver(void) { return 0; }
void dd_steamipc_name(int fd, int peer, struct sockaddr *address, socklen_t *len, socklen_t room);

static int port(int fd, int peer) {
  struct sockaddr_in name = {.sin_family = AF_UNIX};
  socklen_t len = 0;
  dd_steamipc_name(fd, peer, (struct sockaddr *)&name, &len, sizeof(name));
  return len ? ntohs(name.sin_port) : -1;
}

// A game's request that Steam has not read yet when the session is saved.
static void a_waiting_request_is_saved_with_its_connection(const void *name, socklen_t len) {
  struct sockaddr_un server = {.sun_family = AF_UNIX}, own = {.sun_family = AF_UNIX};
  strcpy(server.sun_path, "ipc57343");
  memcpy(own.sun_path, name, len);
  int listener = socket(AF_UNIX, SOCK_STREAM, 0), game = socket(AF_UNIX, SOCK_STREAM, 0);
  assert(bind(listener, (struct sockaddr *)&server, sizeof(server)) == 0 && listen(listener, 1) == 0);
  assert(bind(game, (struct sockaddr *)&own, sizeof(sa_family_t) + len) == 0);
  assert(connect(game, (struct sockaddr *)&server, sizeof(server)) == 0);
  int steam = accept(listener, NULL, NULL);
  assert(send(game, "request", 7, 0) == 7);
  for (int i = 0; i < 3; i++) objs[i] = (struct snap_obj){.kind = OBJ_UNIX, .id = i, .sodomain = AF_UNIX, .sotype = SOCK_STREAM, .peer = -1};
  set.nobjs = 3;
  objs[0].listening = 1;
  sock_dups[0] = dup(listener), sock_dups[1] = dup(game), sock_dups[2] = dup(steam);
  objs[0].namelen = objs[2].namelen = objs[1].peer_namelen = 9;
  strcpy(objs[0].name, "ipc57343"), strcpy(objs[2].name, "ipc57343"), strcpy(objs[1].peer_name, "ipc57343");
  objs[1].namelen = objs[2].peer_namelen = (int)len;
  memcpy(objs[1].name, name, len), memcpy(objs[2].peer_name, name, len);
  objs[1].external = objs[2].external = 1;
  pair_sockets();
  char text[8] = "";
  assert(objs[2].data_len == 7 && objs[1].peer == 2 && objs[2].peer == 1 && !objs[1].external && !objs[2].external && !queues_tainted);
  assert(recv(steam, text, sizeof(text), MSG_DONTWAIT) == 7 && !memcmp(text, "request", 7));
  close(listener), close(game), close(steam);
  memset(objs, 0, 4 * sizeof(*objs));
}

int main(int argc, char **argv) {
  struct { char start, magic[8]; uint32_t port, process; uint64_t inode; } __attribute__((packed)) name =
      {0, "ddsteam", 45678, (uint32_t)getpid(), 1};
  assert(chdir(argv[1]) == 0);
  setrlimit(RLIMIT_NOFILE, &(struct rlimit){40000, 40000});
  objs = calloc(4, sizeof(*objs));
  set.nobjs = 4;
  snapdir = ".";
  objdata = open("objects.data", O_RDWR | O_CREAT, 0600);
  a_waiting_request_is_saved_with_its_connection(&name, sizeof(name));
  close(objdata);
  set.nobjs = 4;
  for (int i = 0; i < 4; i++)
    objs[i] = (struct snap_obj){.kind = OBJ_UNIX, .id = i, .sodomain = AF_UNIX, .sotype = SOCK_STREAM, .peer = i ^ 1};
  objs[1].namelen = sizeof(name);
  memcpy(objs[1].name, &name, sizeof(name));
  objs[0].namelen = objs[2].namelen = 11;
  memcpy(objs[0].name, "/run/ipc123", 11);
  memcpy(objs[2].name, "\0some-other", 11);
  create_objects();
  assert(port(obj_fd(1), 0) == 45678 && port(obj_fd(1), 1) == 57343);
  assert(port(obj_fd(0), 0) == 57343 && port(obj_fd(0), 1) == 45678);
  struct sockaddr_un a;
  socklen_t len = sizeof(a);
  assert(getsockname(obj_fd(2), (struct sockaddr *)&a, &len) == 0 && len == sizeof(sa_family_t));
  assert(port(obj_fd(2), 0) == -1 && port(obj_fd(3), 1) == -1);
  return 0;
}
"""


class DdsnapSteamNameTest(unittest.TestCase):
    def test_a_restored_connection_to_steam_keeps_its_tcp_addresses(self):
        cc, prefix = runner()
        if cc is None:
            self.skipTest("no aarch64 compiler and runner")
        with tempfile.TemporaryDirectory() as tmp:
            src, exe, work = Path(tmp) / "name.c", Path(tmp) / "name", Path(tmp) / "work"
            src.write_text(PROGRAM)
            work.mkdir()
            subprocess.run([cc, "-O1", "-w", "-pthread", "-I", TOOLS / "snapshot", src, TOOLS / "linuxfs/preload/steamipc.c",
                            "-o", exe, "-ldl"], check=True)
            subprocess.run([*prefix, exe, work], check=True, timeout=30)


if __name__ == "__main__":
    unittest.main()
