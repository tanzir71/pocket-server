package dev.tanzir.pocketserver.http;

import java.io.IOException;
import java.io.InputStream;

/**
 * Decodes HTTP/1.1 Transfer-Encoding: chunked request bodies.
 */
public final class ChunkedInputStream extends InputStream {
    private static final int MAX_CHUNK_LINE = 4096;

    private final InputStream in;
    private long remainingInChunk = 0;
    private boolean eof = false;
    private boolean firstChunk = true;

    public ChunkedInputStream(InputStream in) {
        this.in = in;
    }

    @Override
    public int read() throws IOException {
        byte[] b = new byte[1];
        int n = read(b, 0, 1);
        return n < 0 ? -1 : (b[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        if (eof) return -1;
        if (remainingInChunk == 0) {
            if (!firstChunk) {
                expectCrlf();
            }
            firstChunk = false;
            long size = readChunkSize();
            if (size == 0) {
                consumeTrailers();
                eof = true;
                return -1;
            }
            remainingInChunk = size;
        }
        int toRead = (int) Math.min(len, remainingInChunk);
        int n = in.read(b, off, toRead);
        if (n < 0) {
            throw new IOException("Unexpected EOF inside chunk body");
        }
        remainingInChunk -= n;
        return n;
    }

    public boolean isEof() {
        return eof;
    }

    private long readChunkSize() throws IOException {
        String line = readAsciiLine();
        int semi = line.indexOf(';');
        String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
        if (hex.isEmpty()) {
            throw new IOException("Empty chunk size");
        }
        try {
            long val = Long.parseLong(hex, 16);
            if (val < 0) throw new IOException("Negative chunk size");
            return val;
        } catch (NumberFormatException e) {
            throw new IOException("Invalid chunk size: " + hex, e);
        }
    }

    private void expectCrlf() throws IOException {
        int r = in.read();
        int n = in.read();
        if (r != '\r' || n != '\n') {
            throw new IOException("Expected CRLF after chunk payload");
        }
    }

    private void consumeTrailers() throws IOException {
        int count = 0;
        while (true) {
            String line = readAsciiLine();
            if (line.isEmpty()) return;
            if (++count > 50) throw new IOException("Too many chunk trailers");
        }
    }

    private String readAsciiLine() throws IOException {
        StringBuilder sb = new StringBuilder();
        while (true) {
            int c = in.read();
            if (c < 0) throw new IOException("Unexpected EOF reading chunk line");
            if (c == '\r') {
                int lf = in.read();
                if (lf != '\n') throw new IOException("Malformed CRLF in chunk stream");
                return sb.toString();
            }
            if (c == '\n') {
                return sb.toString();
            }
            if (sb.length() >= MAX_CHUNK_LINE) {
                throw new IOException("Chunk line too long");
            }
            sb.append((char) c);
        }
    }
}
