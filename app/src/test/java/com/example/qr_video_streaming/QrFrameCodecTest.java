package com.example.qr_video_streaming;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Random;

public class QrFrameCodecTest {

    private static final String QR_ALPHANUMERIC = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";

    @Test
    public void base45_rfc9285Vectors() {
        assertEquals("BB8", QrFrameCodec.base45Encode("AB".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("%69 VD92EX0", QrFrameCodec.base45Encode("Hello!!".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("UJCLQE7W581", QrFrameCodec.base45Encode("base-45".getBytes(StandardCharsets.US_ASCII)));
        assertArrayEquals("ietf!".getBytes(StandardCharsets.US_ASCII), QrFrameCodec.base45Decode("QED8WEX0"));
    }

    @Test
    public void base45_rejectsInvalid() {
        assertNull(QrFrameCodec.base45Decode(null));
        assertNull(QrFrameCodec.base45Decode("A"));      // longitud % 3 == 1
        assertNull(QrFrameCodec.base45Decode("ab"));     // minúsculas no pertenecen al alfabeto
        assertNull(QrFrameCodec.base45Decode("GGW"));    // 65536 > 0xFFFF
    }

    @Test
    public void frame_roundTripRandomPayloads() {
        Random rnd = new Random(42);
        for (int len = 0; len < 600; len += 7) {
            byte[] payload = new byte[len];
            rnd.nextBytes(payload);
            String text = QrFrameCodec.buildFrame(len * 13, payload);

            for (char c : text.toCharArray()) {
                assertTrue("Carácter fuera del modo alfanumérico: " + c, QR_ALPHANUMERIC.indexOf(c) >= 0);
            }
            QrFrameCodec.Frame f = QrFrameCodec.parseFrame(text);
            assertNotNull(f);
            assertEquals(len * 13, f.id);
            assertArrayEquals(payload, f.payload);
        }
    }

    @Test
    public void frame_rejectsCorruptedOrForeign() {
        String text = QrFrameCodec.buildFrame(7, new byte[]{1, 2, 3, 4, 5});
        char[] chars = text.toCharArray();
        chars[8] = chars[8] == 'A' ? 'B' : 'A';
        assertNull(QrFrameCodec.parseFrame(new String(chars)));
        assertNull(QrFrameCodec.parseFrame(text.substring(0, text.length() - 1)));
        assertNull(QrFrameCodec.parseFrame("https://example.com"));
        assertNull(QrFrameCodec.parseFrame(null));
    }

    @Test
    public void frame_rejectsNegativeId() {
        String text = QrFrameCodec.buildFrame(-1, new byte[]{1, 2, 3});
        assertNull(QrFrameCodec.parseFrame(text));
    }

    @Test
    public void maxPayloadBytes_fitsExactly() {
        for (int maxChars = 20; maxChars < 5000; maxChars += 37) {
            int id = 123;
            int n = QrFrameCodec.maxPayloadBytes(maxChars, id);
            assertTrue(QrFrameCodec.buildFrame(id, new byte[n]).length() <= maxChars);
            assertTrue(QrFrameCodec.buildFrame(id, new byte[n + 1]).length() > maxChars);
        }
    }
}
