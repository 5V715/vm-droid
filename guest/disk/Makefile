CFLAGS ?= -O2 -Wall -Wextra -Werror

vmdroid-disk: vmdroid-disk.c
	$(CC) $(CFLAGS) -D_GNU_SOURCE -o $@ vmdroid-disk.c

clean:
	rm -f vmdroid-disk

.PHONY: clean
