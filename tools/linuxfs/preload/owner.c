#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <unistd.h>

#define FUSE_MAGIC 0x65735546
#define SDCARDFS_MAGIC 0x5dca2df5
#define FAT_MAGIC 0x4d44
#define EXFAT_MAGIC 0x2011bab0

__attribute__((visibility("hidden")))
int dd_is_wineserver(void) {
  static int cached = -1;
  char exe[PATH_MAX];
  const char *base;
  ssize_t n;

  if (cached >= 0) return cached;
  n = readlink("/proc/self/exe", exe, sizeof(exe) - 1);
  if (n <= 0) {
    cached = 0;
    return cached;
  }
  exe[n] = '\0';
  base = strrchr(exe, '/');
  cached = strcmp(base ? base + 1 : exe, "wineserver") == 0;
  return cached;
}

static int has_no_unix_owner(int fd) {
  struct statfs fs;

  if (fstatfs(fd, &fs) != 0) return 0;
  return fs.f_type == FUSE_MAGIC || fs.f_type == SDCARDFS_MAGIC || fs.f_type == FAT_MAGIC ||
         (unsigned int)fs.f_type == EXFAT_MAGIC;
}

__attribute__((visibility("hidden")))
void dd_storage_owner(int fd, struct stat *st) {
  int saved = errno;
  uid_t uid;

  if (st != NULL && dd_is_wineserver()) {
    uid = getuid();
    if (st->st_uid != uid && has_no_unix_owner(fd)) st->st_uid = uid;
  }
  errno = saved;
}

/* wineserver turns a permission list that names nobody it knows into mode 0. On Windows the owner can still open it. */
__attribute__((visibility("hidden")))
int dd_shut_retry(int dirfd, const char *path) {
  int saved = errno, granted = 0;
  static int (*next_fstatat)(int, const char *, struct stat *, int);
  char part[PATH_MAX];
  struct stat st;
  size_t i;

  if (saved != EACCES || path == NULL || strlen(path) >= sizeof(part)) return 0;
  /* The library has its own fstatat, which calls this. */
  if (next_fstatat == NULL) next_fstatat = dlsym(RTLD_NEXT, "fstatat");
  if (next_fstatat == NULL) return 0;
  for (i = 1; path[i - 1] != '\0'; i++) {
    if (path[i] != '/' && path[i] != '\0') continue;
    memcpy(part, path, i);
    part[i] = '\0';
    if (next_fstatat(dirfd, part, &st, 0) != 0) break;
    if (st.st_uid != geteuid() || (st.st_mode & 0777) != 0 || (!S_ISDIR(st.st_mode) && !S_ISREG(st.st_mode))) continue;
    if (fchmodat(dirfd, part, (st.st_mode & 07777) | S_IRWXU, 0) == 0) granted = 1;
  }
  errno = saved;
  return granted;
}

int fchmod(int fd, mode_t mode) {
  static int (*next_fchmod)(int, mode_t);
  int saved = errno, result;

  if (next_fchmod == NULL) next_fchmod = dlsym(RTLD_NEXT, "fchmod");
  if (next_fchmod == NULL) {
    errno = ENOSYS;
    return -1;
  }
  result = next_fchmod(fd, mode);
  if (result != 0 && errno == EPERM && dd_is_wineserver()) {
    if (has_no_unix_owner(fd)) {
      errno = saved;
      return 0;
    }
    errno = EPERM;
  }
  return result;
}
