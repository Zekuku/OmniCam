# Run with LC_ALL=C so length() counts bytes. Only this writer rotates its file.
pattern == "" || $0 ~ pattern {
    bytes = length($0) + 1
    if (size > 0 && size + bytes > limit) {
        close(file)
        command = "p='" file "'; i=" keep "; while [ \"$i\" -gt 0 ]; do " \
                  "n=$((i-1)); src=$p; [ \"$n\" = 0 ] || src=$p.$n; " \
                  "if [ -f \"$src\" ]; then mv -f \"$src\" \"$p.$i\" || exit 1; fi; i=$n; done"
        if (system(command) != 0) exit 1
        size = 0
    }
    print $0 >> file
    fflush(file)
    size += bytes
}
