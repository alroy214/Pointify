/* Portable fixed-layout replay for desktop and Android; never a product entry point. */
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
int pointify_fire_v1(const uint8_t *, size_t, int, int, int, uint8_t *, size_t);
int pointify_fire_v1_delays(int *, size_t);

int main(void) {
    enum { BYTES = 18 * 18 * 4, COUNT = 6 };
    int table[COUNT];
    if (pointify_fire_v1_delays(table, COUNT) != COUNT) return 2;
    for (int i = 0; i < COUNT; ++i) {
        if (putchar(table[i]) == EOF) return 2;
    }
    int eligible;
    while ((eligible = getchar()) != EOF) {
        uint8_t input[BYTES], output[COUNT * BYTES];
        if ((eligible != 0 && eligible != 1) || fread(input, 1, BYTES, stdin) != BYTES) return 2;
        int rendered = pointify_fire_v1(input, sizeof(input), eligible, 9, 9, output, sizeof(output));
        if (putchar(rendered) == EOF ||
            (rendered && fwrite(output, 1, sizeof(output), stdout) != sizeof(output))) return 2;
    }
    return ferror(stdin) || fflush(stdout) == EOF ? 2 : 0;
}
