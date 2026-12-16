/* Sample workload in C.
 * Linux/macOS: gcc samples/hello.c -o samples/hello
 * Windows:     gcc samples\hello.c -o samples\hello.exe
 */
#include <stdio.h>

int main(void) {
    printf("Hello from a compiled C workload\n");
    fflush(stdout);
    return 0;
}
