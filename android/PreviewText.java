package app.pocketlink;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Only for local preview. Never transcode the file being sent or saved. */
final class PreviewText {
    private PreviewText() {}

    static String decode(byte[] b, boolean truncated) {
        if (b.length >= 2 && b[0] == (byte) 0xff && b[1] == (byte) 0xfe)
            return read(b, 2, StandardCharsets.UTF_16LE, truncated, false);
        if (b.length >= 2 && b[0] == (byte) 0xfe && b[1] == (byte) 0xff)
            return read(b, 2, StandardCharsets.UTF_16BE, truncated, false);
        if (b.length >= 3 && b[0] == (byte) 0xef && b[1] == (byte) 0xbb && b[2] == (byte) 0xbf)
            return read(b, 3, StandardCharsets.UTF_8, truncated, false);
        String text = read(b, 0, StandardCharsets.UTF_8, truncated, true);
        if (text == null && Charset.isSupported("GB18030"))
            text = read(b, 0, Charset.forName("GB18030"), truncated, true);
        return text != null ? text : read(b, 0, StandardCharsets.UTF_8, truncated, false);
    }

    private static String read(byte[] b, int start, Charset charset, boolean truncated, boolean strict) {
        CharsetDecoder decoder = charset.newDecoder();
        if (!strict) decoder.onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        CharBuffer chars = CharBuffer.allocate(b.length);
        CoderResult result = decoder.decode(ByteBuffer.wrap(b, start, b.length - start), chars, !truncated);
        if (result.isError()) return null;
        chars.flip();
        return chars.toString();
    }
}
