package com.example.qr_video_streaming;

import java.io.ByteArrayOutputStream;
import java.util.zip.CRC32;

/**
 * Protocolo de transmisión de un frame dentro de un QR.
 *
 * Formato:  QV1:&lt;id&gt;:&lt;payload Base45&gt;:&lt;CRC32 hex&gt;
 *
 * ¿Por qué Base45 y no Base64?
 *   El QR tiene un modo "alfanumérico" que codifica 2 caracteres en 11 bits, pero
 *   sólo admite 0-9, A-Z, espacio y $%*+-./:  (45 símbolos). Base45 (RFC 9285) usa
 *   exactamente ese alfabeto: 2 bytes → 3 caracteres → 16.5 bits (97% de eficiencia).
 *   Base64 obliga al modo "byte" (8 bits por carácter): 3 bytes → 4 chars → 32 bits
 *   (75% de eficiencia). Resultado: ~29% más bytes de imagen en el mismo QR.
 *
 * El id permite al receptor descartar duplicados y contar frames perdidos;
 * el CRC32 garantiza que sólo se muestran frames íntegros.
 *
 * Clase Java pura (sin dependencias de Android) para poder probarla con JUnit.
 */
public final class QrFrameCodec {

    public static final String PREFIX = "QV1:";
    private static final String B45 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";
    private static final int CRC_HEX_LEN = 8;

    private QrFrameCodec() {}

    /** Frame decodificado. */
    public static final class Frame {
        public final int id;
        public final byte[] payload;
        Frame(int id, byte[] payload) { this.id = id; this.payload = payload; }
    }

    // ── Construcción / parseo del frame ─────────────────────────────────────

    public static String buildFrame(int id, byte[] payload) {
        String body = PREFIX + id + ":" + base45Encode(payload);
        // El CRC va al final: así la cadena nunca termina en espacio (carácter válido
        // en Base45) y no hay riesgo de que algún lector lo recorte.
        return body + ":" + crcHex(body);
    }

    /** Devuelve null si el texto no es un frame válido o está corrupto. */
    public static Frame parseFrame(String text) {
        if (text == null || !text.startsWith(PREFIX)) return null;
        int idEnd = text.indexOf(':', PREFIX.length());
        int crcSep = text.lastIndexOf(':');
        if (idEnd < 0 || crcSep <= idEnd || text.length() - crcSep - 1 != CRC_HEX_LEN) return null;

        String body = text.substring(0, crcSep);
        if (!crcHex(body).equals(text.substring(crcSep + 1))) return null;

        try {
            int id = Integer.parseInt(text.substring(PREFIX.length(), idEnd));
            if (id < 0) return null;
            byte[] payload = base45Decode(text.substring(idEnd + 1, crcSep));
            return payload == null ? null : new Frame(id, payload);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Máximo de bytes de payload que caben en {@code maxChars} caracteres de frame. */
    public static int maxPayloadBytes(int maxChars, int id) {
        int overhead = PREFIX.length() + String.valueOf(id).length() + 1 + 1 + CRC_HEX_LEN;
        int chars = maxChars - overhead;
        if (chars <= 0) return 0;
        return (chars / 3) * 2 + (chars % 3 == 2 ? 1 : 0);
    }

    private static String crcHex(String s) {
        CRC32 crc = new CRC32();
        for (int i = 0; i < s.length(); i++) crc.update(s.charAt(i)); // la cadena es ASCII
        String hex = Long.toHexString(crc.getValue()).toUpperCase();
        StringBuilder sb = new StringBuilder(CRC_HEX_LEN);
        for (int i = hex.length(); i < CRC_HEX_LEN; i++) sb.append('0');
        return sb.append(hex).toString();
    }

    // ── Base45 (RFC 9285) ───────────────────────────────────────────────────

    public static String base45Encode(byte[] data) {
        StringBuilder sb = new StringBuilder((data.length / 2) * 3 + 2);
        int i = 0;
        for (; i + 1 < data.length; i += 2) {
            int n = ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
            sb.append(B45.charAt(n % 45));
            sb.append(B45.charAt((n / 45) % 45));
            sb.append(B45.charAt(n / 2025));
        }
        if (i < data.length) {
            int n = data[i] & 0xFF;
            sb.append(B45.charAt(n % 45));
            sb.append(B45.charAt(n / 45));
        }
        return sb.toString();
    }

    /** Devuelve null si la cadena no es Base45 válido. */
    public static byte[] base45Decode(String s) {
        if (s == null || s.length() % 3 == 1) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream((s.length() / 3) * 2 + 1);
        int i = 0;
        for (; i + 2 < s.length(); i += 3) {
            int c = B45.indexOf(s.charAt(i));
            int d = B45.indexOf(s.charAt(i + 1));
            int e = B45.indexOf(s.charAt(i + 2));
            if (c < 0 || d < 0 || e < 0) return null;
            int n = c + d * 45 + e * 2025;
            if (n > 0xFFFF) return null;
            out.write(n >> 8);
            out.write(n & 0xFF);
        }
        if (i < s.length()) {
            int c = B45.indexOf(s.charAt(i));
            int d = B45.indexOf(s.charAt(i + 1));
            if (c < 0 || d < 0) return null;
            int n = c + d * 45;
            if (n > 0xFF) return null;
            out.write(n);
        }
        return out.toByteArray();
    }
}
