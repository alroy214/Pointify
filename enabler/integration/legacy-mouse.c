#include <fcntl.h>
#include <linux/uinput.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

static int event(int fd, unsigned short type, unsigned short code, int value) {
    struct input_event ev = {0};
    ev.type = type; ev.code = code; ev.value = value;
    return write(fd, &ev, sizeof(ev)) == sizeof(ev) ? 0 : -1;
}
int main(void) {
    if (getuid() != 0) return 1;
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) { perror("open uinput"); return 2; }
    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0 ||
        ioctl(fd, UI_SET_KEYBIT, BTN_LEFT) < 0 ||
        ioctl(fd, UI_SET_KEYBIT, BTN_RIGHT) < 0 ||
        ioctl(fd, UI_SET_KEYBIT, BTN_MIDDLE) < 0 ||
        ioctl(fd, UI_SET_EVBIT, EV_REL) < 0 ||
        ioctl(fd, UI_SET_RELBIT, REL_X) < 0 ||
        ioctl(fd, UI_SET_RELBIT, REL_Y) < 0) {
        perror("uinput capabilities"); close(fd); return 3;
    }
    struct uinput_user_dev dev = {0};
    snprintf(dev.name, sizeof(dev.name), "Pointify Lab Relative Mouse");
    dev.id.bustype = BUS_USB; dev.id.vendor = 0x1234; dev.id.product = 0x5678;
    if (write(fd, &dev, sizeof(dev)) != sizeof(dev) || ioctl(fd, UI_DEV_CREATE) < 0) {
        perror("uinput create"); close(fd); return 4;
    }
    puts("LEGACY_MOUSE_REGISTERED"); fflush(stdout);
    sleep(3);
    int result = 0;
    for (int i = 0; i < 55; ++i) {
        if (event(fd, EV_REL, REL_X, i % 2 ? -12 : 12) ||
            event(fd, EV_REL, REL_Y, i % 2 ? -8 : 8) ||
            event(fd, EV_SYN, SYN_REPORT, 0)) { perror("mouse event"); result = 5; break; }
        sleep(1);
    }
    ioctl(fd, UI_DEV_DESTROY); close(fd); return result;
}
