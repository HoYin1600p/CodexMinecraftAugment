package com.hoyin1600p.cma.edition.diagnostic;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** Bounded I/O and memory, even when a log contains a single enormous line. */
final class BoundedLogTail {
    static final int MAX_BYTES = 1_048_576;
    static final int MAX_LINE_CHARACTERS = 8192;
    private BoundedLogTail() { }

    static String read(Path source, int requestedLines) throws IOException {
        try (FileChannel channel = FileChannel.open(source, StandardOpenOption.READ)) {
            long size = channel.size();
            long start = Math.max(0, size - MAX_BYTES);
            ByteBuffer bytes = ByteBuffer.allocate((int) Math.min(size, MAX_BYTES));
            channel.position(start);
            while (bytes.hasRemaining() && channel.read(bytes) > 0) { }
            bytes.flip();
            String text = StandardCharsets.UTF_8.decode(bytes).toString();
            if (start > 0) {
                int newline = text.indexOf('\n');
                text = newline < 0 ? "[oversized log line omitted]\n" : text.substring(newline + 1);
            }
            String[] lines = text.split("\\r?\\n");
            int count = Math.max(1, Math.min(requestedLines, 10000));
            StringBuilder out = new StringBuilder();
            if (start > 0) out.append("[log tail limited to final 1 MiB]\n");
            Arrays.stream(lines).skip(Math.max(0, lines.length - count)).forEach(line -> {
                out.append(line, 0, Math.min(line.length(), MAX_LINE_CHARACTERS));
                if (line.length() > MAX_LINE_CHARACTERS) out.append(" [line truncated]");
                out.append('\n');
            });
            return out.toString();
        }
    }
}
