package com.limelight.shell;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Lightweight PS5 Remote Play control client (zero third-party/native dependencies):
 * - UDP 9302 DDP discovery (SRCH) & wakeup (WAKEUP)
 * - TCP 9295 registration (/sie/ps5/rp/sess/rgst) to obtain rp_regist_key
 *
 * Compatible with Android minSdk 21 and plain JDK 8 (no java.util.Base64 or android.* deps).
 */
public final class PsWakeClient {
    public static final int PS5_DDP_PORT = 9302;
    public static final String PS5_DDP_VERSION = "00030010";
    public static final int PS4_DDP_PORT = 987;
    public static final String PS4_DDP_VERSION = "00020020";
    public static final int REGIST_PORT = 9295;

    private static final String CLIENT_TYPE_MODERN =
            "dabfa2ec873de5839bee8d3f4c0239c4282c07c25c6077a2931afcf0adc0d34f";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final BigInteger TWO_64 = BigInteger.ONE.shiftLeft(64);
    private static final char[] B64_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private static final byte[] PS5_KEYS_0 = new byte[] {
        (byte) 0x24, (byte) 0xd8, (byte) 0xc2, (byte) 0x69, (byte) 0x4c, (byte) 0x67, (byte) 0x78, (byte) 0x71, (byte) 0xee, (byte) 0x31, (byte) 0xbd, (byte) 0x2b, (byte) 0x83, (byte) 0xb2, (byte) 0x1d, (byte) 0x61,
        (byte) 0xc9, (byte) 0xa7, (byte) 0x8e, (byte) 0xed, (byte) 0x9a, (byte) 0xd3, (byte) 0x6a, (byte) 0x6b, (byte) 0x5c, (byte) 0xc8, (byte) 0x35, (byte) 0x79, (byte) 0xa7, (byte) 0x24, (byte) 0xe2, (byte) 0x17,
        (byte) 0x06, (byte) 0x60, (byte) 0x2e, (byte) 0xdf, (byte) 0xf4, (byte) 0xdb, (byte) 0x27, (byte) 0x10, (byte) 0x55, (byte) 0xd9, (byte) 0xea, (byte) 0x16, (byte) 0x4e, (byte) 0x90, (byte) 0x0c, (byte) 0xbf,
        (byte) 0x40, (byte) 0x6f, (byte) 0x54, (byte) 0xa5, (byte) 0x31, (byte) 0x70, (byte) 0x2d, (byte) 0x5d, (byte) 0x1e, (byte) 0x27, (byte) 0xdf, (byte) 0x37, (byte) 0x40, (byte) 0xba, (byte) 0x9d, (byte) 0x5d,
        (byte) 0xff, (byte) 0xe1, (byte) 0x05, (byte) 0x70, (byte) 0x80, (byte) 0xd4, (byte) 0xb7, (byte) 0xc2, (byte) 0x96, (byte) 0x7f, (byte) 0x2f, (byte) 0x42, (byte) 0xeb, (byte) 0x5a, (byte) 0x08, (byte) 0xde,
        (byte) 0xc1, (byte) 0xb5, (byte) 0x52, (byte) 0x15, (byte) 0xf6, (byte) 0xb5, (byte) 0xf2, (byte) 0xd9, (byte) 0x69, (byte) 0xa5, (byte) 0xc7, (byte) 0xc4, (byte) 0x7f, (byte) 0x46, (byte) 0x64, (byte) 0xa4,
        (byte) 0xfd, (byte) 0x46, (byte) 0x98, (byte) 0xa7, (byte) 0xe1, (byte) 0x2a, (byte) 0x8e, (byte) 0x6f, (byte) 0xaf, (byte) 0x65, (byte) 0x42, (byte) 0x28, (byte) 0xb9, (byte) 0xc2, (byte) 0x6f, (byte) 0x3e,
        (byte) 0xe3, (byte) 0xe4, (byte) 0x4e, (byte) 0xe4, (byte) 0x5b, (byte) 0x9d, (byte) 0x60, (byte) 0x10, (byte) 0xb8, (byte) 0x5a, (byte) 0xb0, (byte) 0x7d, (byte) 0x04, (byte) 0x0c, (byte) 0x4c, (byte) 0x24,
        (byte) 0x78, (byte) 0xbd, (byte) 0xb8, (byte) 0xba, (byte) 0xdb, (byte) 0x8f, (byte) 0xe3, (byte) 0xa0, (byte) 0x75, (byte) 0x6d, (byte) 0x28, (byte) 0xc2, (byte) 0x33, (byte) 0x5b, (byte) 0x32, (byte) 0x83,
        (byte) 0xdd, (byte) 0x51, (byte) 0xb0, (byte) 0xa5, (byte) 0x8d, (byte) 0x09, (byte) 0x66, (byte) 0xe4, (byte) 0x5c, (byte) 0xb8, (byte) 0x70, (byte) 0x0b, (byte) 0xe6, (byte) 0x82, (byte) 0x14, (byte) 0xb6,
        (byte) 0xd2, (byte) 0xb0, (byte) 0xc2, (byte) 0xe0, (byte) 0x55, (byte) 0xf3, (byte) 0x84, (byte) 0xad, (byte) 0x9d, (byte) 0x3a, (byte) 0xf8, (byte) 0x77, (byte) 0xf5, (byte) 0x9d, (byte) 0x9a, (byte) 0xa9,
        (byte) 0x7d, (byte) 0xf1, (byte) 0x45, (byte) 0x1b, (byte) 0x9b, (byte) 0x55, (byte) 0x25, (byte) 0xd8, (byte) 0xc1, (byte) 0xff, (byte) 0x03, (byte) 0xa5, (byte) 0x48, (byte) 0x0b, (byte) 0x1b, (byte) 0x19,
        (byte) 0x0c, (byte) 0xbd, (byte) 0xe0, (byte) 0xcd, (byte) 0x48, (byte) 0xf3, (byte) 0x2c, (byte) 0x99, (byte) 0x19, (byte) 0xd6, (byte) 0xb8, (byte) 0xbb, (byte) 0xd6, (byte) 0x35, (byte) 0x43, (byte) 0x6f,
        (byte) 0x71, (byte) 0xe3, (byte) 0xef, (byte) 0x3e, (byte) 0x97, (byte) 0xb8, (byte) 0xe9, (byte) 0x40, (byte) 0xa8, (byte) 0x47, (byte) 0xe0, (byte) 0xe0, (byte) 0x01, (byte) 0x16, (byte) 0x9d, (byte) 0xa7,
        (byte) 0xe5, (byte) 0x94, (byte) 0x4b, (byte) 0x1d, (byte) 0xd2, (byte) 0x80, (byte) 0xa2, (byte) 0x7f, (byte) 0xf2, (byte) 0x98, (byte) 0x10, (byte) 0x38, (byte) 0x0d, (byte) 0xb8, (byte) 0x56, (byte) 0xc3,
        (byte) 0x7a, (byte) 0x4b, (byte) 0x4c, (byte) 0x85, (byte) 0xec, (byte) 0x2f, (byte) 0x23, (byte) 0x89, (byte) 0xaf, (byte) 0xd5, (byte) 0xba, (byte) 0x9a, (byte) 0xad, (byte) 0xb0, (byte) 0x61, (byte) 0x9c,
        (byte) 0x51, (byte) 0xb4, (byte) 0x6d, (byte) 0x02, (byte) 0x49, (byte) 0x26, (byte) 0xa4, (byte) 0x34, (byte) 0x84, (byte) 0x20, (byte) 0x35, (byte) 0x30, (byte) 0x23, (byte) 0x0a, (byte) 0x47, (byte) 0x14,
        (byte) 0x32, (byte) 0x1a, (byte) 0x96, (byte) 0x0e, (byte) 0xe8, (byte) 0x0f, (byte) 0x96, (byte) 0x96, (byte) 0xd4, (byte) 0xba, (byte) 0x68, (byte) 0x3a, (byte) 0x67, (byte) 0x15, (byte) 0x74, (byte) 0xe0,
        (byte) 0xd6, (byte) 0x60, (byte) 0x4c, (byte) 0x68, (byte) 0x50, (byte) 0x73, (byte) 0x14, (byte) 0x2f, (byte) 0x11, (byte) 0x59, (byte) 0xac, (byte) 0xc8, (byte) 0x32, (byte) 0xd1, (byte) 0xdb, (byte) 0x4c,
        (byte) 0x8a, (byte) 0x94, (byte) 0x75, (byte) 0x33, (byte) 0x61, (byte) 0xd1, (byte) 0xd4, (byte) 0xfd, (byte) 0xaa, (byte) 0x6a, (byte) 0x61, (byte) 0x68, (byte) 0xd8, (byte) 0xae, (byte) 0x31, (byte) 0x4f,
        (byte) 0xb8, (byte) 0x07, (byte) 0x7b, (byte) 0x27, (byte) 0x0f, (byte) 0xf9, (byte) 0x0b, (byte) 0xb0, (byte) 0xc2, (byte) 0x64, (byte) 0xb3, (byte) 0x72, (byte) 0xea, (byte) 0x8b, (byte) 0x87, (byte) 0x40,
        (byte) 0x09, (byte) 0xb4, (byte) 0x82, (byte) 0xb4, (byte) 0xad, (byte) 0x76, (byte) 0xf9, (byte) 0x36, (byte) 0x05, (byte) 0x60, (byte) 0x89, (byte) 0xc8, (byte) 0x20, (byte) 0xeb, (byte) 0xa5, (byte) 0xf1,
        (byte) 0x51, (byte) 0x0b, (byte) 0x27, (byte) 0xa7, (byte) 0xf0, (byte) 0x76, (byte) 0x84, (byte) 0x96, (byte) 0xeb, (byte) 0xb1, (byte) 0x2e, (byte) 0xc2, (byte) 0x85, (byte) 0x28, (byte) 0xbc, (byte) 0x48,
        (byte) 0x34, (byte) 0xd4, (byte) 0x01, (byte) 0x8d, (byte) 0x5b, (byte) 0x25, (byte) 0x54, (byte) 0xe0, (byte) 0xc4, (byte) 0x4f, (byte) 0xa0, (byte) 0xfa, (byte) 0x99, (byte) 0x8d, (byte) 0x6d, (byte) 0x7a,
        (byte) 0x64, (byte) 0xb1, (byte) 0xa9, (byte) 0x5d, (byte) 0xa4, (byte) 0xf9, (byte) 0xf5, (byte) 0x22, (byte) 0xeb, (byte) 0x9a, (byte) 0xf4, (byte) 0xa8, (byte) 0x7a, (byte) 0x78, (byte) 0x4b, (byte) 0x7f,
        (byte) 0xe2, (byte) 0x8b, (byte) 0x04, (byte) 0x50, (byte) 0x43, (byte) 0x7d, (byte) 0x26, (byte) 0x2d, (byte) 0x19, (byte) 0x98, (byte) 0x38, (byte) 0x6a, (byte) 0x4f, (byte) 0x2d, (byte) 0x30, (byte) 0x15,
        (byte) 0x2e, (byte) 0x4f, (byte) 0xcd, (byte) 0xb9, (byte) 0xce, (byte) 0x9e, (byte) 0x8d, (byte) 0x12, (byte) 0xc9, (byte) 0xfe, (byte) 0x33, (byte) 0x8b, (byte) 0x84, (byte) 0xce, (byte) 0x5b, (byte) 0x40,
        (byte) 0xe3, (byte) 0x7f, (byte) 0x72, (byte) 0x6d, (byte) 0x6c, (byte) 0x8a, (byte) 0x6a, (byte) 0x9e, (byte) 0x54, (byte) 0xf1, (byte) 0xe3, (byte) 0x64, (byte) 0x5d, (byte) 0x6e, (byte) 0x7f, (byte) 0xac,
        (byte) 0x1a, (byte) 0xe7, (byte) 0xf7, (byte) 0xfa, (byte) 0x00, (byte) 0x22, (byte) 0xed, (byte) 0x2b, (byte) 0x23, (byte) 0xfa, (byte) 0x58, (byte) 0xc5, (byte) 0xeb, (byte) 0x44, (byte) 0x92, (byte) 0x5d,
        (byte) 0xcc, (byte) 0xaa, (byte) 0x82, (byte) 0x9f, (byte) 0x23, (byte) 0xfb, (byte) 0xa6, (byte) 0xc9, (byte) 0x65, (byte) 0x2a, (byte) 0xe0, (byte) 0x79, (byte) 0x12, (byte) 0x65, (byte) 0x2c, (byte) 0x34,
        (byte) 0xc5, (byte) 0x23, (byte) 0x16, (byte) 0xc9, (byte) 0xcc, (byte) 0x05, (byte) 0x30, (byte) 0xf3, (byte) 0x96, (byte) 0x0b, (byte) 0x90, (byte) 0x67, (byte) 0x1a, (byte) 0xa7, (byte) 0x69, (byte) 0x4c,
        (byte) 0x3e, (byte) 0x43, (byte) 0x24, (byte) 0x9d, (byte) 0x4e, (byte) 0x68, (byte) 0xbd, (byte) 0x8b, (byte) 0x75, (byte) 0x6e, (byte) 0x9d, (byte) 0x07, (byte) 0x6f, (byte) 0x1a, (byte) 0x6a, (byte) 0xba
    };

    private static final byte[] PS5_KEYS_1 = new byte[] {
        (byte) 0x79, (byte) 0x4d, (byte) 0x78, (byte) 0x30, (byte) 0xfe, (byte) 0x10, (byte) 0x52, (byte) 0x4c, (byte) 0xa8, (byte) 0x90, (byte) 0x5b, (byte) 0x9a, (byte) 0x7e, (byte) 0x5f, (byte) 0xd3, (byte) 0xe1,
        (byte) 0x13, (byte) 0xe0, (byte) 0xf1, (byte) 0x0f, (byte) 0xa3, (byte) 0xe7, (byte) 0xbb, (byte) 0x45, (byte) 0x7f, (byte) 0xdc, (byte) 0x8e, (byte) 0xd5, (byte) 0xf1, (byte) 0x04, (byte) 0x5c, (byte) 0x78,
        (byte) 0x51, (byte) 0xef, (byte) 0xf8, (byte) 0x65, (byte) 0x59, (byte) 0x03, (byte) 0x39, (byte) 0x84, (byte) 0x37, (byte) 0xae, (byte) 0x59, (byte) 0xdf, (byte) 0x23, (byte) 0xb6, (byte) 0x60, (byte) 0x34,
        (byte) 0xe6, (byte) 0x4b, (byte) 0xe2, (byte) 0xf5, (byte) 0x4c, (byte) 0x13, (byte) 0xc6, (byte) 0xda, (byte) 0xf9, (byte) 0xfd, (byte) 0xb3, (byte) 0x65, (byte) 0x84, (byte) 0xd6, (byte) 0x45, (byte) 0xec,
        (byte) 0x2c, (byte) 0x00, (byte) 0xf2, (byte) 0xed, (byte) 0xdc, (byte) 0xcb, (byte) 0x93, (byte) 0x6e, (byte) 0x61, (byte) 0x46, (byte) 0xe5, (byte) 0xd6, (byte) 0x01, (byte) 0x94, (byte) 0xee, (byte) 0x78,
        (byte) 0x85, (byte) 0x0e, (byte) 0x68, (byte) 0x5e, (byte) 0xb5, (byte) 0x5b, (byte) 0xcd, (byte) 0xd3, (byte) 0x63, (byte) 0x41, (byte) 0xfc, (byte) 0x81, (byte) 0x43, (byte) 0x1c, (byte) 0x6f, (byte) 0x7c,
        (byte) 0xba, (byte) 0xe8, (byte) 0xbd, (byte) 0x86, (byte) 0x31, (byte) 0xd5, (byte) 0x70, (byte) 0x7f, (byte) 0xb5, (byte) 0x4a, (byte) 0x90, (byte) 0x3e, (byte) 0x84, (byte) 0xe1, (byte) 0x71, (byte) 0xe0,
        (byte) 0x02, (byte) 0x99, (byte) 0xf4, (byte) 0x71, (byte) 0xe7, (byte) 0x02, (byte) 0xed, (byte) 0x36, (byte) 0xaf, (byte) 0xde, (byte) 0x56, (byte) 0xc2, (byte) 0x90, (byte) 0xe0, (byte) 0xae, (byte) 0xc2,
        (byte) 0xf9, (byte) 0xaf, (byte) 0x53, (byte) 0xc6, (byte) 0xd8, (byte) 0x62, (byte) 0x16, (byte) 0x32, (byte) 0x27, (byte) 0xfb, (byte) 0x6e, (byte) 0x9b, (byte) 0x48, (byte) 0xc6, (byte) 0xea, (byte) 0xff,
        (byte) 0x6f, (byte) 0x78, (byte) 0x02, (byte) 0x22, (byte) 0x98, (byte) 0x2c, (byte) 0x1f, (byte) 0xbf, (byte) 0xb0, (byte) 0x8e, (byte) 0xa9, (byte) 0x39, (byte) 0xbc, (byte) 0xdf, (byte) 0x17, (byte) 0xde,
        (byte) 0xd7, (byte) 0x0e, (byte) 0xe1, (byte) 0x7a, (byte) 0x01, (byte) 0x0e, (byte) 0xc3, (byte) 0x87, (byte) 0xfc, (byte) 0xaa, (byte) 0xe4, (byte) 0x6b, (byte) 0x0f, (byte) 0x5b, (byte) 0x0a, (byte) 0xf1,
        (byte) 0x18, (byte) 0x19, (byte) 0x8a, (byte) 0xe5, (byte) 0x2c, (byte) 0x36, (byte) 0x9b, (byte) 0x40, (byte) 0x30, (byte) 0x99, (byte) 0x24, (byte) 0x94, (byte) 0x48, (byte) 0xd7, (byte) 0x47, (byte) 0xb2,
        (byte) 0xaf, (byte) 0x6b, (byte) 0x8c, (byte) 0x40, (byte) 0x9e, (byte) 0x4d, (byte) 0x6d, (byte) 0x34, (byte) 0x07, (byte) 0xc1, (byte) 0x26, (byte) 0x2f, (byte) 0xbb, (byte) 0x14, (byte) 0xf7, (byte) 0xbc,
        (byte) 0x36, (byte) 0x52, (byte) 0xbd, (byte) 0x84, (byte) 0xfe, (byte) 0x4a, (byte) 0x9a, (byte) 0xf4, (byte) 0x8a, (byte) 0xdb, (byte) 0x34, (byte) 0x89, (byte) 0xaa, (byte) 0xf1, (byte) 0x0d, (byte) 0x94,
        (byte) 0x0b, (byte) 0x92, (byte) 0xf4, (byte) 0x1c, (byte) 0xe4, (byte) 0x6c, (byte) 0x79, (byte) 0x2d, (byte) 0x6e, (byte) 0xc0, (byte) 0x19, (byte) 0x0a, (byte) 0xd5, (byte) 0x55, (byte) 0x94, (byte) 0x14,
        (byte) 0x05, (byte) 0x13, (byte) 0xc2, (byte) 0x62, (byte) 0x23, (byte) 0xb3, (byte) 0xd4, (byte) 0x26, (byte) 0xc4, (byte) 0x44, (byte) 0x56, (byte) 0x7a, (byte) 0xcd, (byte) 0x1c, (byte) 0xea, (byte) 0xd4,
        (byte) 0x74, (byte) 0xb9, (byte) 0x36, (byte) 0x40, (byte) 0x9f, (byte) 0x08, (byte) 0xfb, (byte) 0x49, (byte) 0x62, (byte) 0x05, (byte) 0x92, (byte) 0x98, (byte) 0xad, (byte) 0x1d, (byte) 0x9f, (byte) 0x8a,
        (byte) 0x76, (byte) 0x8b, (byte) 0xd4, (byte) 0x0f, (byte) 0x21, (byte) 0x40, (byte) 0x76, (byte) 0xb6, (byte) 0x16, (byte) 0x91, (byte) 0x45, (byte) 0x93, (byte) 0x66, (byte) 0xcc, (byte) 0x12, (byte) 0xea,
        (byte) 0x4d, (byte) 0xf4, (byte) 0x09, (byte) 0xe2, (byte) 0xac, (byte) 0x33, (byte) 0xd0, (byte) 0x6f, (byte) 0x43, (byte) 0x51, (byte) 0x07, (byte) 0x3e, (byte) 0xd7, (byte) 0x95, (byte) 0x2c, (byte) 0x1e,
        (byte) 0x1f, (byte) 0x0c, (byte) 0x24, (byte) 0xb3, (byte) 0x0e, (byte) 0x3a, (byte) 0xef, (byte) 0x95, (byte) 0xf5, (byte) 0xeb, (byte) 0x77, (byte) 0xdd, (byte) 0x20, (byte) 0xf2, (byte) 0x35, (byte) 0x98,
        (byte) 0xf2, (byte) 0xae, (byte) 0xa9, (byte) 0x66, (byte) 0xe6, (byte) 0x13, (byte) 0xef, (byte) 0x5d, (byte) 0x3a, (byte) 0x2d, (byte) 0x66, (byte) 0xed, (byte) 0xe2, (byte) 0x1e, (byte) 0xe9, (byte) 0x32,
        (byte) 0x4a, (byte) 0x40, (byte) 0xbf, (byte) 0x37, (byte) 0xc6, (byte) 0x70, (byte) 0x29, (byte) 0xd9, (byte) 0x8c, (byte) 0xa1, (byte) 0x61, (byte) 0x4a, (byte) 0x29, (byte) 0x3d, (byte) 0xc7, (byte) 0x55,
        (byte) 0x9c, (byte) 0x94, (byte) 0x9e, (byte) 0xc9, (byte) 0x11, (byte) 0x45, (byte) 0x10, (byte) 0x28, (byte) 0xa7, (byte) 0x27, (byte) 0xd1, (byte) 0xd3, (byte) 0xd0, (byte) 0x84, (byte) 0x79, (byte) 0xc7,
        (byte) 0xa9, (byte) 0xb0, (byte) 0xf6, (byte) 0xaf, (byte) 0x45, (byte) 0x8c, (byte) 0x3c, (byte) 0xd4, (byte) 0xdf, (byte) 0x3b, (byte) 0xf7, (byte) 0x0d, (byte) 0xa2, (byte) 0x4f, (byte) 0x13, (byte) 0x97,
        (byte) 0x78, (byte) 0x27, (byte) 0xf0, (byte) 0x48, (byte) 0xc0, (byte) 0xa5, (byte) 0xab, (byte) 0x83, (byte) 0x01, (byte) 0x05, (byte) 0xd0, (byte) 0x12, (byte) 0xd7, (byte) 0x1e, (byte) 0x12, (byte) 0x3a,
        (byte) 0x4e, (byte) 0x98, (byte) 0x77, (byte) 0xae, (byte) 0xba, (byte) 0xb1, (byte) 0x4e, (byte) 0xb5, (byte) 0x3b, (byte) 0x59, (byte) 0xca, (byte) 0x6d, (byte) 0xa5, (byte) 0x11, (byte) 0x80, (byte) 0x91,
        (byte) 0x9c, (byte) 0x07, (byte) 0x69, (byte) 0x59, (byte) 0x5a, (byte) 0x53, (byte) 0x70, (byte) 0x7c, (byte) 0x95, (byte) 0x97, (byte) 0x11, (byte) 0x6d, (byte) 0x66, (byte) 0x8d, (byte) 0xa3, (byte) 0xbd,
        (byte) 0xbb, (byte) 0x2d, (byte) 0xb0, (byte) 0xbf, (byte) 0x9b, (byte) 0x10, (byte) 0xcb, (byte) 0xc7, (byte) 0x0f, (byte) 0x5b, (byte) 0x7e, (byte) 0x67, (byte) 0xe2, (byte) 0xb0, (byte) 0x4b, (byte) 0xba,
        (byte) 0x10, (byte) 0x12, (byte) 0xb9, (byte) 0xbc, (byte) 0x97, (byte) 0xfd, (byte) 0x48, (byte) 0xe4, (byte) 0x8a, (byte) 0xc1, (byte) 0x0f, (byte) 0xa1, (byte) 0x30, (byte) 0x9d, (byte) 0x56, (byte) 0x20,
        (byte) 0x24, (byte) 0x1a, (byte) 0x7d, (byte) 0x5b, (byte) 0xa0, (byte) 0xb4, (byte) 0xbe, (byte) 0x9d, (byte) 0x38, (byte) 0x4f, (byte) 0xb4, (byte) 0x56, (byte) 0xa8, (byte) 0x4d, (byte) 0x13, (byte) 0x7c,
        (byte) 0x44, (byte) 0xe8, (byte) 0x84, (byte) 0x97, (byte) 0xeb, (byte) 0x78, (byte) 0x2c, (byte) 0x52, (byte) 0x85, (byte) 0xe4, (byte) 0xa2, (byte) 0xf6, (byte) 0xf3, (byte) 0xd9, (byte) 0x71, (byte) 0x9e,
        (byte) 0xee, (byte) 0xb8, (byte) 0x11, (byte) 0x47, (byte) 0xfb, (byte) 0xa9, (byte) 0x1b, (byte) 0xc7, (byte) 0x40, (byte) 0xc6, (byte) 0xe1, (byte) 0x19, (byte) 0x6d, (byte) 0x50, (byte) 0xa1, (byte) 0x2a
    };

    private static final byte[] HMAC_KEY_PS5 = new byte[] {
        (byte) 0x46, (byte) 0x46, (byte) 0x87, (byte) 0xb3, (byte) 0x49, (byte) 0xca, (byte) 0x8c, (byte) 0xe8, (byte) 0x59, (byte) 0xc5, (byte) 0x27, (byte) 0x0f, (byte) 0x5d, (byte) 0x7a, (byte) 0x69, (byte) 0xd6
    };

    private static final byte[] PS5_AUTH_KEYS_A = new byte[] {
        (byte) 0x7f, (byte) 0xae, (byte) 0x83, (byte) 0x20, (byte) 0x47, (byte) 0x39, (byte) 0xb6, (byte) 0x5b, (byte) 0x23, (byte) 0x9b, (byte) 0x5c, (byte) 0xa5, (byte) 0x37, (byte) 0xc4, (byte) 0xdf, (byte) 0x59,
        (byte) 0x2a, (byte) 0xb3, (byte) 0xfd, (byte) 0xb2, (byte) 0x32, (byte) 0x86, (byte) 0x3c, (byte) 0xe7, (byte) 0x1a, (byte) 0x96, (byte) 0x14, (byte) 0x9d, (byte) 0xb1, (byte) 0xd9, (byte) 0x90, (byte) 0x72,
        (byte) 0x88, (byte) 0xac, (byte) 0xe4, (byte) 0x14, (byte) 0x77, (byte) 0x23, (byte) 0x04, (byte) 0x9e, (byte) 0x30, (byte) 0xec, (byte) 0x3f, (byte) 0x27, (byte) 0xe7, (byte) 0xc2, (byte) 0xb1, (byte) 0x76,
        (byte) 0xa1, (byte) 0xee, (byte) 0x5d, (byte) 0xea, (byte) 0xc0, (byte) 0xb9, (byte) 0x68, (byte) 0xee, (byte) 0xa2, (byte) 0x61, (byte) 0xb9, (byte) 0xb4, (byte) 0x69, (byte) 0x12, (byte) 0x09, (byte) 0x90,
        (byte) 0xff, (byte) 0x23, (byte) 0xbb, (byte) 0x18, (byte) 0x93, (byte) 0x56, (byte) 0xff, (byte) 0x48, (byte) 0xd8, (byte) 0xd3, (byte) 0x71, (byte) 0xa1, (byte) 0xc3, (byte) 0x61, (byte) 0x30, (byte) 0x83,
        (byte) 0x54, (byte) 0x05, (byte) 0x6b, (byte) 0x8d, (byte) 0x42, (byte) 0x56, (byte) 0x04, (byte) 0x01, (byte) 0xd8, (byte) 0x0b, (byte) 0xe7, (byte) 0x83, (byte) 0x0a, (byte) 0x66, (byte) 0xb2, (byte) 0x94,
        (byte) 0x52, (byte) 0x17, (byte) 0x28, (byte) 0x5c, (byte) 0xe5, (byte) 0x10, (byte) 0xc7, (byte) 0x77, (byte) 0x03, (byte) 0xba, (byte) 0x51, (byte) 0x89, (byte) 0x73, (byte) 0x6a, (byte) 0x28, (byte) 0x68,
        (byte) 0xb1, (byte) 0x67, (byte) 0x78, (byte) 0x79, (byte) 0x4c, (byte) 0x6e, (byte) 0xb1, (byte) 0x97, (byte) 0xb3, (byte) 0xb7, (byte) 0x7f, (byte) 0x54, (byte) 0xa7, (byte) 0x02, (byte) 0x55, (byte) 0x35,
        (byte) 0xe7, (byte) 0x56, (byte) 0x6b, (byte) 0xc3, (byte) 0x3c, (byte) 0xee, (byte) 0x89, (byte) 0x31, (byte) 0xd5, (byte) 0xf1, (byte) 0x23, (byte) 0x5c, (byte) 0xec, (byte) 0x45, (byte) 0x3c, (byte) 0x55,
        (byte) 0x33, (byte) 0x17, (byte) 0x20, (byte) 0xa0, (byte) 0x76, (byte) 0x17, (byte) 0x23, (byte) 0x3f, (byte) 0x76, (byte) 0xac, (byte) 0xb4, (byte) 0xcc, (byte) 0x07, (byte) 0x5a, (byte) 0x62, (byte) 0x22,
        (byte) 0x58, (byte) 0x96, (byte) 0x15, (byte) 0xc9, (byte) 0xf8, (byte) 0x19, (byte) 0x7b, (byte) 0xa0, (byte) 0x07, (byte) 0xb3, (byte) 0x01, (byte) 0xc8, (byte) 0xfc, (byte) 0xe0, (byte) 0xb6, (byte) 0xf4,
        (byte) 0x30, (byte) 0xb6, (byte) 0x68, (byte) 0x87, (byte) 0x50, (byte) 0x06, (byte) 0x98, (byte) 0x54, (byte) 0x51, (byte) 0x2b, (byte) 0x2e, (byte) 0x57, (byte) 0x15, (byte) 0x01, (byte) 0x1f, (byte) 0x85,
        (byte) 0xba, (byte) 0xfa, (byte) 0x39, (byte) 0xec, (byte) 0xcf, (byte) 0xe8, (byte) 0x12, (byte) 0x88, (byte) 0x30, (byte) 0x83, (byte) 0xa6, (byte) 0x2a, (byte) 0xd2, (byte) 0x08, (byte) 0xd5, (byte) 0xae,
        (byte) 0xfb, (byte) 0x2f, (byte) 0x13, (byte) 0x83, (byte) 0xce, (byte) 0x0a, (byte) 0x24, (byte) 0xcb, (byte) 0x42, (byte) 0x7a, (byte) 0xa6, (byte) 0x26, (byte) 0x6d, (byte) 0x52, (byte) 0xd6, (byte) 0x9b,
        (byte) 0xab, (byte) 0xca, (byte) 0x48, (byte) 0x53, (byte) 0x9e, (byte) 0x31, (byte) 0x05, (byte) 0x5d, (byte) 0x50, (byte) 0x78, (byte) 0xe5, (byte) 0x0d, (byte) 0x2d, (byte) 0x87, (byte) 0x7c, (byte) 0x83,
        (byte) 0x3f, (byte) 0xbc, (byte) 0x19, (byte) 0xae, (byte) 0x90, (byte) 0x1b, (byte) 0xce, (byte) 0x02, (byte) 0x1d, (byte) 0x75, (byte) 0xd3, (byte) 0xd1, (byte) 0x6f, (byte) 0xd1, (byte) 0xc2, (byte) 0xf0,
        (byte) 0x48, (byte) 0xf0, (byte) 0xb3, (byte) 0x37, (byte) 0x05, (byte) 0x4d, (byte) 0xbe, (byte) 0x69, (byte) 0x27, (byte) 0xda, (byte) 0x04, (byte) 0xc2, (byte) 0x33, (byte) 0xa3, (byte) 0x45, (byte) 0xb1,
        (byte) 0x71, (byte) 0x71, (byte) 0xe0, (byte) 0xf3, (byte) 0xcc, (byte) 0x8b, (byte) 0xa6, (byte) 0x18, (byte) 0x88, (byte) 0x6d, (byte) 0x1e, (byte) 0x2f, (byte) 0x3c, (byte) 0x6b, (byte) 0x69, (byte) 0x89,
        (byte) 0xe6, (byte) 0xc5, (byte) 0xf9, (byte) 0x00, (byte) 0xca, (byte) 0x32, (byte) 0x9f, (byte) 0x20, (byte) 0x87, (byte) 0xd7, (byte) 0xea, (byte) 0x15, (byte) 0x18, (byte) 0xbb, (byte) 0xe0, (byte) 0x24,
        (byte) 0x45, (byte) 0x0c, (byte) 0xe7, (byte) 0xc2, (byte) 0x1a, (byte) 0xbc, (byte) 0xcc, (byte) 0xff, (byte) 0x6d, (byte) 0x3f, (byte) 0x15, (byte) 0x57, (byte) 0x94, (byte) 0x1c, (byte) 0xa2, (byte) 0x25,
        (byte) 0x61, (byte) 0xa2, (byte) 0xb1, (byte) 0xef, (byte) 0x31, (byte) 0xa8, (byte) 0xa9, (byte) 0x02, (byte) 0x1a, (byte) 0xa2, (byte) 0x89, (byte) 0xf8, (byte) 0xec, (byte) 0xee, (byte) 0x97, (byte) 0xf6,
        (byte) 0x9d, (byte) 0x95, (byte) 0xf3, (byte) 0xc7, (byte) 0x5d, (byte) 0xcb, (byte) 0x12, (byte) 0x08, (byte) 0x2c, (byte) 0x49, (byte) 0xe1, (byte) 0xd5, (byte) 0x93, (byte) 0x67, (byte) 0x52, (byte) 0xa3,
        (byte) 0x9e, (byte) 0xe5, (byte) 0x44, (byte) 0x62, (byte) 0xee, (byte) 0xeb, (byte) 0xbe, (byte) 0xa4, (byte) 0x9a, (byte) 0x95, (byte) 0x3d, (byte) 0xb3, (byte) 0x69, (byte) 0x3f, (byte) 0xda, (byte) 0x9a,
        (byte) 0xf3, (byte) 0xe2, (byte) 0x0b, (byte) 0x72, (byte) 0x55, (byte) 0x13, (byte) 0x8b, (byte) 0x97, (byte) 0x12, (byte) 0x58, (byte) 0xf4, (byte) 0x4a, (byte) 0x52, (byte) 0x36, (byte) 0xc6, (byte) 0x42,
        (byte) 0x6c, (byte) 0x78, (byte) 0xc9, (byte) 0x8b, (byte) 0x44, (byte) 0xbc, (byte) 0x85, (byte) 0x80, (byte) 0x93, (byte) 0xba, (byte) 0x6c, (byte) 0xe3, (byte) 0xd2, (byte) 0x39, (byte) 0x95, (byte) 0xc6,
        (byte) 0x58, (byte) 0x14, (byte) 0xc5, (byte) 0xa2, (byte) 0xd9, (byte) 0xef, (byte) 0x2d, (byte) 0x9d, (byte) 0x97, (byte) 0xf7, (byte) 0xec, (byte) 0x55, (byte) 0xf7, (byte) 0x2e, (byte) 0x4c, (byte) 0x0f,
        (byte) 0xe8, (byte) 0xb8, (byte) 0x34, (byte) 0x86, (byte) 0x45, (byte) 0xfc, (byte) 0xf4, (byte) 0x61, (byte) 0x93, (byte) 0x4a, (byte) 0x7f, (byte) 0x2c, (byte) 0x3f, (byte) 0xeb, (byte) 0xd1, (byte) 0xce,
        (byte) 0xc3, (byte) 0xd2, (byte) 0x1c, (byte) 0xc1, (byte) 0x0e, (byte) 0x4a, (byte) 0x44, (byte) 0xf7, (byte) 0x74, (byte) 0xce, (byte) 0x00, (byte) 0x69, (byte) 0x43, (byte) 0x99, (byte) 0xbd, (byte) 0xb7,
        (byte) 0x7d, (byte) 0x2b, (byte) 0x99, (byte) 0xce, (byte) 0x22, (byte) 0x3b, (byte) 0x2d, (byte) 0xc9, (byte) 0x6f, (byte) 0x4d, (byte) 0x38, (byte) 0x87, (byte) 0x45, (byte) 0x20, (byte) 0xc5, (byte) 0x67,
        (byte) 0x11, (byte) 0x13, (byte) 0xe6, (byte) 0xe7, (byte) 0x86, (byte) 0x68, (byte) 0x92, (byte) 0x93, (byte) 0x0a, (byte) 0x71, (byte) 0xa5, (byte) 0x5b, (byte) 0x95, (byte) 0x01, (byte) 0xae, (byte) 0x09,
        (byte) 0x17, (byte) 0xd5, (byte) 0xd7, (byte) 0x2f, (byte) 0x9e, (byte) 0x56, (byte) 0x86, (byte) 0xd1, (byte) 0x98, (byte) 0x9c, (byte) 0x24, (byte) 0xa2, (byte) 0x82, (byte) 0x84, (byte) 0xad, (byte) 0xee,
        (byte) 0x07, (byte) 0xfa, (byte) 0xcf, (byte) 0xea, (byte) 0x1b, (byte) 0xe7, (byte) 0x6d, (byte) 0xc1, (byte) 0xf3, (byte) 0x8a, (byte) 0x0b, (byte) 0x21, (byte) 0x4e, (byte) 0x66, (byte) 0x47, (byte) 0xa4
    };

    private static final byte[] PS5_AUTH_KEYS_B = new byte[] {
        (byte) 0xe1, (byte) 0x34, (byte) 0x17, (byte) 0x1d, (byte) 0xf5, (byte) 0x17, (byte) 0xda, (byte) 0xe1, (byte) 0x1b, (byte) 0xe6, (byte) 0x0c, (byte) 0x73, (byte) 0x35, (byte) 0xd4, (byte) 0x6b, (byte) 0x42,
        (byte) 0xf4, (byte) 0xb6, (byte) 0x93, (byte) 0x72, (byte) 0xae, (byte) 0x46, (byte) 0x40, (byte) 0x5d, (byte) 0x26, (byte) 0x30, (byte) 0x98, (byte) 0xf8, (byte) 0xc7, (byte) 0xbe, (byte) 0xb7, (byte) 0x2c,
        (byte) 0xcf, (byte) 0x79, (byte) 0x70, (byte) 0x90, (byte) 0xc5, (byte) 0x7a, (byte) 0xf3, (byte) 0xb1, (byte) 0x3d, (byte) 0x59, (byte) 0x08, (byte) 0x59, (byte) 0xe1, (byte) 0x41, (byte) 0xae, (byte) 0x65,
        (byte) 0x1d, (byte) 0x37, (byte) 0xb5, (byte) 0xa7, (byte) 0x8b, (byte) 0x19, (byte) 0x8a, (byte) 0x50, (byte) 0x50, (byte) 0x2d, (byte) 0xa9, (byte) 0x89, (byte) 0x4e, (byte) 0x6e, (byte) 0x7d, (byte) 0xbf,
        (byte) 0x29, (byte) 0x89, (byte) 0xb6, (byte) 0x11, (byte) 0x32, (byte) 0xdb, (byte) 0x0d, (byte) 0x75, (byte) 0x58, (byte) 0xe2, (byte) 0x9a, (byte) 0x1a, (byte) 0x1b, (byte) 0x08, (byte) 0x66, (byte) 0x2a,
        (byte) 0x30, (byte) 0x9b, (byte) 0x97, (byte) 0xbe, (byte) 0x9f, (byte) 0x0c, (byte) 0x1e, (byte) 0x4e, (byte) 0xff, (byte) 0x3a, (byte) 0xe2, (byte) 0x06, (byte) 0x15, (byte) 0xba, (byte) 0x57, (byte) 0x9d,
        (byte) 0x49, (byte) 0x42, (byte) 0xdb, (byte) 0x52, (byte) 0x4b, (byte) 0xbb, (byte) 0xd9, (byte) 0x63, (byte) 0x8f, (byte) 0x6d, (byte) 0x9d, (byte) 0x3b, (byte) 0xd7, (byte) 0xe3, (byte) 0x49, (byte) 0xbc,
        (byte) 0xdc, (byte) 0x76, (byte) 0xac, (byte) 0x59, (byte) 0xe6, (byte) 0xe3, (byte) 0x56, (byte) 0x81, (byte) 0x1d, (byte) 0x29, (byte) 0xf9, (byte) 0x65, (byte) 0x48, (byte) 0xc3, (byte) 0x70, (byte) 0x50,
        (byte) 0xd4, (byte) 0x88, (byte) 0xbf, (byte) 0x3a, (byte) 0x7e, (byte) 0x00, (byte) 0x22, (byte) 0xb2, (byte) 0x8a, (byte) 0x80, (byte) 0xfe, (byte) 0xf9, (byte) 0x75, (byte) 0x1a, (byte) 0xd1, (byte) 0xcc,
        (byte) 0x19, (byte) 0x07, (byte) 0x60, (byte) 0x62, (byte) 0xdc, (byte) 0x4b, (byte) 0x99, (byte) 0x64, (byte) 0x95, (byte) 0xea, (byte) 0xf6, (byte) 0xcc, (byte) 0xfc, (byte) 0x97, (byte) 0xe5, (byte) 0x7f,
        (byte) 0xeb, (byte) 0xfc, (byte) 0xda, (byte) 0xf3, (byte) 0x42, (byte) 0x3a, (byte) 0x43, (byte) 0xb0, (byte) 0xd2, (byte) 0x24, (byte) 0xfe, (byte) 0x04, (byte) 0xd1, (byte) 0x31, (byte) 0x47, (byte) 0x77,
        (byte) 0x55, (byte) 0xbc, (byte) 0x0a, (byte) 0x75, (byte) 0x90, (byte) 0x82, (byte) 0xa2, (byte) 0x18, (byte) 0x2f, (byte) 0x12, (byte) 0x26, (byte) 0x31, (byte) 0x92, (byte) 0xeb, (byte) 0x47, (byte) 0x38,
        (byte) 0x6e, (byte) 0x45, (byte) 0xe0, (byte) 0x99, (byte) 0x83, (byte) 0x80, (byte) 0x74, (byte) 0x02, (byte) 0xe3, (byte) 0x04, (byte) 0xe6, (byte) 0x7a, (byte) 0x64, (byte) 0xc9, (byte) 0x08, (byte) 0x8a,
        (byte) 0xf0, (byte) 0x99, (byte) 0x34, (byte) 0x26, (byte) 0xa2, (byte) 0xa5, (byte) 0xc8, (byte) 0x15, (byte) 0xe9, (byte) 0x91, (byte) 0x6f, (byte) 0xd7, (byte) 0xc1, (byte) 0xc7, (byte) 0xe6, (byte) 0xc5,
        (byte) 0x5d, (byte) 0x2c, (byte) 0x6b, (byte) 0x55, (byte) 0xbb, (byte) 0x5b, (byte) 0x44, (byte) 0xd1, (byte) 0xf8, (byte) 0x36, (byte) 0x9b, (byte) 0x81, (byte) 0x19, (byte) 0x3a, (byte) 0x47, (byte) 0x18,
        (byte) 0xd7, (byte) 0xae, (byte) 0xf2, (byte) 0xb8, (byte) 0xb1, (byte) 0xc1, (byte) 0xb7, (byte) 0xd6, (byte) 0xe8, (byte) 0x9f, (byte) 0x6a, (byte) 0x68, (byte) 0x31, (byte) 0x7d, (byte) 0xbe, (byte) 0xf3,
        (byte) 0x9f, (byte) 0xf2, (byte) 0xe2, (byte) 0x37, (byte) 0x41, (byte) 0x09, (byte) 0x86, (byte) 0x52, (byte) 0x3f, (byte) 0xac, (byte) 0xa4, (byte) 0x98, (byte) 0x4e, (byte) 0x42, (byte) 0x6c, (byte) 0x81,
        (byte) 0x64, (byte) 0x31, (byte) 0x6b, (byte) 0xfd, (byte) 0xf8, (byte) 0x01, (byte) 0x75, (byte) 0x14, (byte) 0xac, (byte) 0xb5, (byte) 0x18, (byte) 0x2f, (byte) 0xef, (byte) 0xd5, (byte) 0x42, (byte) 0x4d,
        (byte) 0x2d, (byte) 0x39, (byte) 0x2c, (byte) 0x11, (byte) 0x24, (byte) 0x22, (byte) 0x0f, (byte) 0xac, (byte) 0x65, (byte) 0xbf, (byte) 0xd6, (byte) 0xda, (byte) 0xef, (byte) 0x82, (byte) 0x00, (byte) 0xfb,
        (byte) 0x62, (byte) 0x2c, (byte) 0x8d, (byte) 0xd8, (byte) 0xb6, (byte) 0x77, (byte) 0x6e, (byte) 0x1a, (byte) 0x2a, (byte) 0xa5, (byte) 0x34, (byte) 0xda, (byte) 0xad, (byte) 0x75, (byte) 0x64, (byte) 0x88,
        (byte) 0x6c, (byte) 0xb0, (byte) 0x18, (byte) 0xce, (byte) 0xc8, (byte) 0xed, (byte) 0x82, (byte) 0x5d, (byte) 0x4d, (byte) 0x18, (byte) 0x43, (byte) 0x89, (byte) 0x57, (byte) 0x06, (byte) 0xfd, (byte) 0xc2,
        (byte) 0x5c, (byte) 0x82, (byte) 0x23, (byte) 0x2b, (byte) 0x43, (byte) 0x7f, (byte) 0x55, (byte) 0xec, (byte) 0xf8, (byte) 0xfb, (byte) 0x23, (byte) 0xed, (byte) 0x49, (byte) 0x92, (byte) 0x1d, (byte) 0xcf,
        (byte) 0x3b, (byte) 0x6a, (byte) 0xad, (byte) 0x42, (byte) 0x07, (byte) 0x1a, (byte) 0x76, (byte) 0x5e, (byte) 0xda, (byte) 0x5a, (byte) 0x23, (byte) 0x44, (byte) 0x1d, (byte) 0x2d, (byte) 0xc9, (byte) 0xec,
        (byte) 0x61, (byte) 0xf2, (byte) 0x9b, (byte) 0x4f, (byte) 0xb4, (byte) 0x12, (byte) 0x33, (byte) 0x4d, (byte) 0x6a, (byte) 0x86, (byte) 0xe2, (byte) 0xf0, (byte) 0xd9, (byte) 0x4d, (byte) 0x45, (byte) 0x7a,
        (byte) 0x09, (byte) 0x8a, (byte) 0x95, (byte) 0xed, (byte) 0xd9, (byte) 0x86, (byte) 0x2a, (byte) 0xf2, (byte) 0xc6, (byte) 0xfd, (byte) 0x72, (byte) 0x2f, (byte) 0x3d, (byte) 0x18, (byte) 0x9f, (byte) 0x7f,
        (byte) 0xab, (byte) 0x50, (byte) 0x48, (byte) 0x85, (byte) 0x71, (byte) 0x0d, (byte) 0x68, (byte) 0x55, (byte) 0x91, (byte) 0x96, (byte) 0xa2, (byte) 0x87, (byte) 0x51, (byte) 0xda, (byte) 0xf8, (byte) 0x4c,
        (byte) 0xb0, (byte) 0x45, (byte) 0xbd, (byte) 0x9f, (byte) 0x98, (byte) 0x8d, (byte) 0x5a, (byte) 0x50, (byte) 0x47, (byte) 0x65, (byte) 0x68, (byte) 0x6f, (byte) 0xc3, (byte) 0x08, (byte) 0x78, (byte) 0x4c,
        (byte) 0x90, (byte) 0xc2, (byte) 0x56, (byte) 0xa9, (byte) 0x62, (byte) 0x03, (byte) 0xd1, (byte) 0xbd, (byte) 0x77, (byte) 0x54, (byte) 0x70, (byte) 0x6a, (byte) 0x96, (byte) 0xce, (byte) 0xbd, (byte) 0xe0,
        (byte) 0x57, (byte) 0xcb, (byte) 0xf4, (byte) 0x4d, (byte) 0x2c, (byte) 0x8f, (byte) 0xb8, (byte) 0x2c, (byte) 0xae, (byte) 0x4e, (byte) 0x31, (byte) 0x4d, (byte) 0xee, (byte) 0xb9, (byte) 0x50, (byte) 0x31,
        (byte) 0x75, (byte) 0x30, (byte) 0xff, (byte) 0xb1, (byte) 0xfc, (byte) 0xef, (byte) 0x2e, (byte) 0x05, (byte) 0x08, (byte) 0x28, (byte) 0x3d, (byte) 0x44, (byte) 0x8a, (byte) 0x4a, (byte) 0x03, (byte) 0xe3,
        (byte) 0x54, (byte) 0x69, (byte) 0x13, (byte) 0xd5, (byte) 0x9b, (byte) 0x68, (byte) 0x12, (byte) 0x5b, (byte) 0x4a, (byte) 0xcf, (byte) 0xa2, (byte) 0xb9, (byte) 0x50, (byte) 0x9f, (byte) 0xc0, (byte) 0xcc,
        (byte) 0x1b, (byte) 0xcd, (byte) 0x10, (byte) 0xd7, (byte) 0x92, (byte) 0x29, (byte) 0x65, (byte) 0x1e, (byte) 0x02, (byte) 0x8d, (byte) 0x08, (byte) 0x4e, (byte) 0x68, (byte) 0xd3, (byte) 0x70, (byte) 0xf7
    };

    private static final int CTRL_MSG_LOGIN_PIN_REQ = 0x0004;
    private static final int CTRL_MSG_SESSION_ID = 0x0033;
    private static final int CTRL_MSG_GOTO_BED = 0x0050;
    private static final int CTRL_MSG_HEARTBEAT_REQ = 0x00fe;
    private static final int CTRL_MSG_HEARTBEAT_REP = 0x01fe;
    private static final byte[] SESSION_OSTYPE = "Win10.0.0\0".getBytes(StandardCharsets.US_ASCII);

    private PsWakeClient() {}

    public static final class DdpHost {
        public final String ip;
        public final int statusCode;
        public final String statusReason;
        /** "awake", "standby", or "unknown". */
        public final String state;
        public final String hostId;
        public final String hostName;
        public final String hostType;
        public final String systemVersion;
        public final String runningAppName;
        public final Map<String, String> headers;

        public DdpHost(
                String ip,
                int statusCode,
                String statusReason,
                String state,
                String hostId,
                String hostName,
                String hostType,
                String systemVersion,
                String runningAppName,
                Map<String, String> headers
        ) {
            this.ip = ip;
            this.statusCode = statusCode;
            this.statusReason = statusReason;
            this.state = state;
            this.hostId = hostId;
            this.hostName = hostName;
            this.hostType = hostType;
            this.systemVersion = systemVersion;
            this.runningAppName = runningAppName;
            this.headers = headers;
        }
    }

    public static final class RegistrationResult {
        public final String host;
        public final String nickname;
        public final String registKeyPlaintext;
        /** Unsigned 64-bit value stored in Java long; format via toUnsignedDecimal(). */
        public final long userCredential;
        public final String rpKeyHex;
        public final String rpKeyType;
        public final String mac;
        public final String accountIdB64;
        public final long registeredAt;

        public RegistrationResult(
                String host,
                String nickname,
                String registKeyPlaintext,
                long userCredential,
                String rpKeyHex,
                String rpKeyType,
                String mac,
                String accountIdB64,
                long registeredAt
        ) {
            this.host = host;
            this.nickname = nickname;
            this.registKeyPlaintext = registKeyPlaintext;
            this.userCredential = userCredential;
            this.rpKeyHex = rpKeyHex;
            this.rpKeyType = rpKeyType;
            this.mac = mac;
            this.accountIdB64 = accountIdB64;
            this.registeredAt = registeredAt;
        }
    }

    public static byte[] formatSearchPacket(String protocolVersion) {
        String s = "SRCH * HTTP/1.1\ndevice-discovery-protocol-version:" + protocolVersion + "\n\0";
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    public static byte[] formatWakeupPacket(long userCredential, String protocolVersion) {
        String s = "WAKEUP * HTTP/1.1\n"
                + "client-type:vr\n"
                + "auth-type:R\n"
                + "model:w\n"
                + "app-type:r\n"
                + "user-credential:" + toUnsignedDecimal(userCredential) + "\n"
                + "device-discovery-protocol-version:" + protocolVersion + "\n\0";
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    public static long parseRegistKeyToCredential(String registKeyHex) {
        if (registKeyHex == null) {
            throw new IllegalArgumentException("registKeyHex is null");
        }
        String cleaned = registKeyHex.trim().toLowerCase(Locale.US)
                .replace(":", "").replace(" ", "");
        if (cleaned.startsWith("0x")) {
            cleaned = cleaned.substring(2);
        }
        if (cleaned.isEmpty() || cleaned.length() > 16) {
            throw new IllegalArgumentException("invalid regist key hex length: " + cleaned.length());
        }
        BigInteger bi = new BigInteger(cleaned, 16);
        return bi.longValue();
    }

    public static String toUnsignedDecimal(long value) {
        if (value >= 0) {
            return Long.toString(value);
        }
        return BigInteger.valueOf(value).add(TWO_64).toString(10);
    }

    public static String encodePsnAccountIdFromDecimal(String numericUserId) {
        BigInteger id = new BigInteger(numericUserId.trim(), 10);
        if (id.signum() < 0 || id.bitLength() > 64) {
            throw new IllegalArgumentException("PSN user id out of uint64 range");
        }
        long val = id.longValue();
        byte[] le = new byte[8];
        for (int i = 0; i < 8; i++) {
            le[i] = (byte) ((val >>> (8 * i)) & 0xff);
        }
        return base64Encode(le);
    }

    public static DdpHost parseDdpResponse(byte[] raw, int length, String senderIp) {
        int end = length;
        while (end > 0 && raw[end - 1] == 0) {
            end--;
        }
        String text = new String(raw, 0, end, StandardCharsets.UTF_8).trim();
        Map<String, String> headers = new LinkedHashMap<>();
        int statusCode = -1;
        String statusReason = "";
        if (!text.isEmpty()) {
            String[] lines = text.split("\r?\n");
            if (lines.length > 0) {
                String[] parts = lines[0].trim().split("\\s+", 3);
                if (parts.length >= 2 && parts[0].toUpperCase(Locale.US).startsWith("HTTP/")) {
                    try {
                        statusCode = Integer.parseInt(parts[1]);
                    } catch (NumberFormatException ignored) {
                        statusCode = -1;
                    }
                    if (parts.length >= 3) {
                        statusReason = parts[2];
                    }
                }
            }
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i].trim();
                int idx = line.indexOf(':');
                if (idx <= 0) {
                    continue;
                }
                headers.put(
                        line.substring(0, idx).trim().toLowerCase(Locale.US),
                        line.substring(idx + 1).trim()
                );
            }
        }
        String state = statusCode == 200 ? "awake" : (statusCode == 620 ? "standby" : "unknown");
        return new DdpHost(
                senderIp,
                statusCode,
                statusReason,
                state,
                headers.get("host-id"),
                headers.get("host-name"),
                headers.get("host-type"),
                headers.get("system-version"),
                headers.get("running-app-name"),
                headers
        );
    }

    public static List<DdpHost> search(String hostOrNull, int timeoutMs, boolean ps4) throws Exception {
        int port = ps4 ? PS4_DDP_PORT : PS5_DDP_PORT;
        String version = ps4 ? PS4_DDP_VERSION : PS5_DDP_VERSION;
        byte[] packet = formatSearchPacket(version);
        InetAddress target = InetAddress.getByName(
                (hostOrNull == null || hostOrNull.trim().isEmpty()) ? "255.255.255.255" : hostOrNull.trim()
        );
        Map<String, DdpHost> found = new LinkedHashMap<>();
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setBroadcast(true);
            sock.setSoTimeout(250);
            sock.send(new DatagramPacket(packet, packet.length, target, port));

            long deadline = System.currentTimeMillis() + Math.max(250, timeoutMs);
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < deadline) {
                try {
                    DatagramPacket recv = new DatagramPacket(buf, buf.length);
                    sock.receive(recv);
                    String ip = recv.getAddress() != null ? recv.getAddress().getHostAddress() : "";
                    DdpHost parsed = parseDdpResponse(recv.getData(), recv.getLength(), ip);
                    String key = parsed.hostId != null ? parsed.hostId : ip;
                    found.put(key, parsed);
                    if (hostOrNull != null && !hostOrNull.trim().isEmpty()) {
                        break;
                    }
                } catch (SocketTimeoutException ignored) {
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    public static void wakeup(
            String host,
            long userCredential,
            boolean ps4,
            int repeat,
            int intervalMs
    ) throws Exception {
        int port = ps4 ? PS4_DDP_PORT : PS5_DDP_PORT;
        String version = ps4 ? PS4_DDP_VERSION : PS5_DDP_VERSION;
        byte[] packet = formatWakeupPacket(userCredential, version);
        InetAddress target = InetAddress.getByName(host.trim());
        int count = Math.max(1, repeat);
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setBroadcast(true);
            for (int i = 0; i < count; i++) {
                sock.send(new DatagramPacket(packet, packet.length, target, port));
                if (i + 1 < count && intervalMs > 0) {
                    Thread.sleep(intervalMs);
                }
            }
        }
    }

    public static byte[] deriveRegistBright(int key0Off, int pin) {
        if (key0Off < 0 || key0Off >= 0x20) {
            throw new IllegalArgumentException("key0Off out of range: " + key0Off);
        }
        byte[] bright = new byte[16];
        for (int i = 0; i < 16; i++) {
            bright[i] = PS5_KEYS_0[i * 0x20 + key0Off];
        }
        bright[0x0c] ^= (byte) ((pin >>> 24) & 0xff);
        bright[0x0d] ^= (byte) ((pin >>> 16) & 0xff);
        bright[0x0e] ^= (byte) ((pin >>> 8) & 0xff);
        bright[0x0f] ^= (byte) (pin & 0xff);
        return bright;
    }

    public static byte[] deriveAeropause(int key1Off, byte[] ambassador) {
        if (key1Off < 0 || key1Off >= 0x20) {
            throw new IllegalArgumentException("key1Off out of range: " + key1Off);
        }
        if (ambassador == null || ambassador.length != 16) {
            throw new IllegalArgumentException("ambassador must be 16 bytes");
        }
        byte[] out = new byte[16];
        int wurzelbert = (-0x2d) & 0xff;
        for (int i = 0; i < 16; i++) {
            int a = ambassador[i] & 0xff;
            int k = PS5_KEYS_1[i * 0x20 + key1Off] & 0xff;
            out[i] = (byte) (((a ^ k) + wurzelbert + i) & 0xff);
        }
        return out;
    }

    public static byte[] deriveIv(byte[] ambassador, long counter) throws Exception {
        byte[] msg = new byte[24];
        System.arraycopy(ambassador, 0, msg, 0, 16);
        for (int i = 0; i < 8; i++) {
            msg[16 + i] = (byte) ((counter >>> (56 - i * 8)) & 0xff);
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(HMAC_KEY_PS5, "HmacSHA256"));
        byte[] digest = mac.doFinal(msg);
        return Arrays.copyOf(digest, 16);
    }

    public static byte[] aes128Cfb128(byte[] data, byte[] key, byte[] iv, boolean encrypt) throws Exception {
        Cipher cipher;
        try {
            cipher = Cipher.getInstance("AES/CFB128/NoPadding");
        } catch (Exception fallback) {
            cipher = Cipher.getInstance("AES/CFB/NoPadding");
        }
        cipher.init(
                encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new IvParameterSpec(iv)
        );
        return cipher.doFinal(data);
    }

    static final class BuiltRegistRequest {
        final byte[] bytes;
        final byte[] bright;
        final byte[] iv;

        BuiltRegistRequest(byte[] bytes, byte[] bright, byte[] iv) {
            this.bytes = bytes;
            this.bright = bright;
            this.iv = iv;
        }
    }

    static BuiltRegistRequest buildRegistRequest(
            String accountIdB64,
            int pin,
            byte[] ambassador,
            byte[] prefix
    ) throws Exception {
        if (prefix.length != 0x1e0) {
            throw new IllegalArgumentException("prefix must be 0x1e0 bytes");
        }
        byte[] buf = Arrays.copyOf(prefix, prefix.length);
        int key0Off = buf[0x18d] & 0x1f;
        int key1Off = (buf[0] & 0xff) >>> 3;

        byte[] bright = deriveRegistBright(key0Off, pin);
        byte[] aeropause = deriveAeropause(key1Off, ambassador);
        System.arraycopy(aeropause, 8, buf, 0xc7, 8);
        System.arraycopy(aeropause, 0, buf, 0x191, 8);

        byte[] inner = ("Client-Type: " + CLIENT_TYPE_MODERN + "\r\n"
                + "Np-AccountId: " + accountIdB64 + "\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] iv = deriveIv(ambassador, 0L);
        byte[] encInner = aes128Cfb128(inner, bright, iv, true);

        int payloadLen = buf.length + encInner.length;
        byte[] header = ("POST /sie/ps5/rp/sess/rgst HTTP/1.1\r\n HTTP/1.1\r\n"
                + "HOST: 10.0.2.15\r\n"
                + "User-Agent: remoteplay Windows\r\n"
                + "Connection: close\r\n"
                + "Content-Length: " + payloadLen + "\r\n"
                + "RP-Version: 1.0\r\n\r\n").getBytes(StandardCharsets.US_ASCII);

        ByteArrayOutputStream out = new ByteArrayOutputStream(header.length + payloadLen);
        out.write(header);
        out.write(buf);
        out.write(encInner);
        return new BuiltRegistRequest(out.toByteArray(), bright, iv);
    }

    public static RegistrationResult parseRegistPayload(
            String host,
            String accountIdB64,
            byte[] plaintext
    ) {
        Map<String, String> headers = parseHttpHeaders(plaintext);
        String regHex = headers.get("ps5-registkey");
        String regPlain = "";
        long userCred = -1L;
        if (regHex != null && !regHex.isEmpty()) {
            byte[] regBytes = hexToBytes(regHex);
            int nul = regBytes.length;
            for (int i = 0; i < regBytes.length; i++) {
                if (regBytes[i] == 0) {
                    nul = i;
                    break;
                }
            }
            regPlain = new String(regBytes, 0, nul, StandardCharsets.US_ASCII).trim();
            if (!regPlain.isEmpty()) {
                userCred = parseRegistKeyToCredential(regPlain);
            }
        }
        if (userCred < 0L && regPlain.isEmpty()) {
            throw new IllegalStateException("PS5 registration response missing PS5-RegistKey");
        }
        String macHex = headers.get("ps5-mac");
        String macFormatted = "";
        if (macHex != null && macHex.length() == 12) {
            StringBuilder sb = new StringBuilder(17);
            for (int i = 0; i < 12; i += 2) {
                if (i > 0) sb.append(':');
                sb.append(macHex.substring(i, i + 2).toUpperCase(Locale.US));
            }
            macFormatted = sb.toString();
        }
        return new RegistrationResult(
                host,
                headers.get("ps5-nickname"),
                regPlain,
                userCred,
                headers.get("rp-key"),
                headers.get("rp-keytype"),
                macFormatted,
                accountIdB64,
                System.currentTimeMillis() / 1000L
        );
    }

    public static RegistrationResult register(
            String host,
            String pinStr,
            String accountIdB64,
            boolean broadcast,
            int timeoutMs
    ) throws Exception {
        String digits = pinStr == null ? "" : pinStr.trim().replace(" ", "").replace("-", "");
        if (!digits.matches("\\d{8}")) {
            throw new IllegalArgumentException("PS5 PIN must be exactly 8 digits");
        }
        int pin = Integer.parseInt(digits, 10);
        byte[] decodedAcc = base64Decode(accountIdB64.trim());
        if (decodedAcc.length != 8) {
            throw new IllegalArgumentException("PSN Account ID must decode to 8 bytes");
        }
        String normalizedAcc = base64Encode(decodedAcc);

        // Step 1: UDP 9295 SRC3 -> RES3
        String foundIp = null;
        try (DatagramSocket udp = new DatagramSocket()) {
            udp.setBroadcast(broadcast);
            udp.setSoTimeout(Math.max(500, timeoutMs));
            byte[] src = "SRC3\0".getBytes(StandardCharsets.US_ASCII);
            udp.send(new DatagramPacket(src, src.length, InetAddress.getByName(host.trim()), REGIST_PORT));
            long deadline = System.currentTimeMillis() + Math.max(500, timeoutMs);
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < deadline) {
                udp.setSoTimeout((int) Math.max(100, deadline - System.currentTimeMillis()));
                DatagramPacket recv = new DatagramPacket(buf, buf.length);
                udp.receive(recv);
                if (recv.getLength() >= 4
                        && buf[0] == 'R' && buf[1] == 'E' && buf[2] == 'S' && buf[3] == '3') {
                    foundIp = recv.getAddress().getHostAddress();
                    break;
                }
            }
        }
        if (foundIp == null) {
            throw new SocketTimeoutException("Timed out waiting for RES3 from PS5");
        }

        Thread.sleep(100);

        // Step 2: TCP 9295 POST /sie/ps5/rp/sess/rgst
        byte[] amb = new byte[16];
        RANDOM.nextBytes(amb);
        byte[] prefix = new byte[0x1e0];
        Arrays.fill(prefix, (byte) 'A');
        BuiltRegistRequest req = buildRegistRequest(normalizedAcc, pin, amb, prefix);

        byte[] bodyBytes;
        try (Socket tcp = new Socket()) {
            tcp.connect(new InetSocketAddress(foundIp, REGIST_PORT), timeoutMs);
            tcp.setSoTimeout(timeoutMs);
            OutputStream os = tcp.getOutputStream();
            os.write(req.bytes);
            os.flush();

            InputStream is = tcp.getInputStream();
            ByteArrayOutputStream rawBuf = new ByteArrayOutputStream();
            byte[] chunk = new byte[1500];
            int headerEnd = -1;
            while (rawBuf.size() < 4096) {
                int n = is.read(chunk);
                if (n <= 0) break;
                rawBuf.write(chunk, 0, n);
                byte[] cur = rawBuf.toByteArray();
                headerEnd = indexOfHeaderEnd(cur);
                if (headerEnd >= 0) break;
            }
            if (headerEnd < 0) {
                throw new IllegalStateException("Invalid HTTP response from PS5");
            }
            byte[] all = rawBuf.toByteArray();
            String headText = new String(all, 0, headerEnd, StandardCharsets.UTF_8);
            String[] lines = headText.split("\r?\n");
            int statusCode = -1;
            if (lines.length > 0) {
                String[] parts = lines[0].trim().split("\\s+", 3);
                if (parts.length >= 2) {
                    statusCode = Integer.parseInt(parts[1]);
                }
            }
            Map<String, String> headers = parseHttpHeaders(
                    headText.substring(Math.min(headText.length(), lines[0].length())).getBytes(StandardCharsets.UTF_8)
            );
            if (statusCode != 200) {
                String reason = headers.get("rp-application-reason");
                throw new IllegalStateException("PS5 registration HTTP " + statusCode
                        + (reason != null ? " RP-Application-Reason=" + reason : ""));
            }
            String clStr = headers.get("content-length");
            int contentLen = clStr != null ? Integer.parseInt(clStr) : 0;
            ByteArrayOutputStream bodyBuf = new ByteArrayOutputStream(Math.max(0, contentLen));
            int bodyStart = headerEnd + 4;
            if (all.length > bodyStart) {
                bodyBuf.write(all, bodyStart, all.length - bodyStart);
            }
            while (bodyBuf.size() < contentLen) {
                int n = is.read(chunk, 0, Math.min(chunk.length, contentLen - bodyBuf.size()));
                if (n <= 0) break;
                bodyBuf.write(chunk, 0, n);
            }
            bodyBytes = Arrays.copyOf(bodyBuf.toByteArray(), contentLen);
        }

        byte[] plaintext = aes128Cfb128(bodyBytes, req.bright, req.iv, false);
        return parseRegistPayload(foundIp, normalizedAcc, plaintext);
    }

    public static byte[] parseRpKeyHex(String rpKeyHex) {
        if (rpKeyHex == null || rpKeyHex.trim().isEmpty()) {
            throw new IllegalArgumentException("当前绑定不含待机凭据（rp_key），请使用 PIN 重新绑定");
        }
        byte[] bytes = hexToBytes(rpKeyHex);
        if (bytes.length != 16) {
            throw new IllegalArgumentException("rp_key 长度异常: " + bytes.length);
        }
        return bytes;
    }

    private static final class SessionAuthKeys {
        final byte[] bright;
        final byte[] ambassador;
        SessionAuthKeys(byte[] bright, byte[] ambassador) {
            this.bright = bright;
            this.ambassador = ambassador;
        }
    }

    private static SessionAuthKeys deriveSessionAuth(byte[] nonce, byte[] morning) {
        int aRow = ((nonce[0] & 0xff) >>> 3) * 16;
        int bRow = ((nonce[7] & 0xff) >>> 3) * 16;
        byte[] ambassador = new byte[16];
        byte[] bright = new byte[16];
        for (int i = 0; i < 16; i++) {
            ambassador[i] = (byte) ((((nonce[i] & 0xff) - 0x2d - i) & 0xff) ^ (PS5_AUTH_KEYS_A[aRow + i] & 0xff));
            bright[i] = (byte) ((((morning[i] & 0xff) + 0x18 + i) & 0xff) ^ (nonce[i] & 0xff) ^ (PS5_AUTH_KEYS_B[bRow + i] & 0xff));
        }
        return new SessionAuthKeys(bright, ambassador);
    }

    private static byte[] buildCtrlFrame(int msgType, byte[] payload) {
        int len = payload != null ? payload.length : 0;
        byte[] out = new byte[8 + len];
        out[0] = (byte) ((len >>> 24) & 0xff);
        out[1] = (byte) ((len >>> 16) & 0xff);
        out[2] = (byte) ((len >>> 8) & 0xff);
        out[3] = (byte) (len & 0xff);
        out[4] = (byte) ((msgType >>> 8) & 0xff);
        out[5] = (byte) (msgType & 0xff);
        out[6] = 0;
        out[7] = 0;
        if (len > 0) {
            System.arraycopy(payload, 0, out, 8, len);
        }
        return out;
    }

    private static String formatRpReason(String reason) {
        if (reason == null || reason.trim().isEmpty()) {
            return "未知原因";
        }
        String clean = reason.trim();
        String hex = (clean.startsWith("0x") || clean.startsWith("0X")) ? clean.substring(2) : clean;
        try {
            long code = Long.parseLong(hex, 16);
            if (code == 0x80108b10L) return "PS5 远程游玩正被其他设备占用 (0x80108b10)";
            if (code == 0x80108b09L) return "PS5 绑定凭据失效，请重新 PIN 绑定 (0x80108b09)";
            if (code == 0x80108b02L) return "PSN 账号不匹配，请重新 PIN 绑定 (0x80108b02)";
            if (code == 0x80108b15L) return "PS5 远程游玩服务异常 (0x80108b15)";
            if (code == 0x80108b11L) return "PS5 远程游玩协议版本不匹配 (0x80108b11)";
        } catch (NumberFormatException ignored) {
        }
        return "RP-Application-Reason=" + clean;
    }

    private static final class HttpHead {
        final int statusCode;
        final Map<String, String> headers;
        final byte[] trailing;
        HttpHead(int statusCode, Map<String, String> headers, byte[] trailing) {
            this.statusCode = statusCode;
            this.headers = headers;
            this.trailing = trailing;
        }
    }

    private static HttpHead readHttpResponseHead(InputStream is) throws Exception {
        ByteArrayOutputStream rawBuf = new ByteArrayOutputStream();
        byte[] chunk = new byte[1500];
        int headerEnd = -1;
        while (rawBuf.size() < 4096) {
            int n = is.read(chunk);
            if (n <= 0) break;
            rawBuf.write(chunk, 0, n);
            byte[] cur = rawBuf.toByteArray();
            headerEnd = indexOfHeaderEnd(cur);
            if (headerEnd >= 0) break;
        }
        if (headerEnd < 0) {
            throw new IllegalStateException("PS5 HTTP 响应头无效或连接已断开");
        }
        byte[] all = rawBuf.toByteArray();
        String headText = new String(all, 0, headerEnd, StandardCharsets.UTF_8);
        String[] lines = headText.split("\r?\n");
        int statusCode = -1;
        if (lines.length > 0) {
            String[] parts = lines[0].trim().split("\\s+", 3);
            if (parts.length >= 2) {
                statusCode = Integer.parseInt(parts[1]);
            }
        }
        Map<String, String> headers = parseHttpHeaders(
                headText.substring(Math.min(headText.length(), lines[0].length())).getBytes(StandardCharsets.UTF_8)
        );
        byte[] trailing = Arrays.copyOfRange(all, headerEnd + 4, all.length);
        return new HttpHead(statusCode, headers, trailing);
    }

    public static void sleep(String host, String registKeyPlaintext, byte[] rpKey, int timeoutMs) throws Exception {
        sleepOnPort(host, REGIST_PORT, registKeyPlaintext, rpKey, timeoutMs);
    }

    public static void sleepOnPort(
            String host,
            int port,
            String registKeyPlaintext,
            byte[] rpKey,
            int timeoutMs
    ) throws Exception {
        String target = host != null ? host.trim() : "";
        if (target.isEmpty()) {
            throw new IllegalArgumentException("缺少 PS5 IP 地址");
        }
        String regPlain = registKeyPlaintext != null ? registKeyPlaintext.trim() : "";
        if (regPlain.isEmpty()) {
            throw new IllegalArgumentException("PS5 注册凭据为空，请重新 PIN 绑定");
        }
        if (rpKey == null || rpKey.length != 16) {
            throw new IllegalArgumentException("当前绑定不含有效待机凭据（rp_key），请使用 PIN 重新绑定");
        }
        int safeTimeout = Math.max(1500, Math.min(timeoutMs, 15000));

        // Step 1: GET /sie/ps5/rp/sess/init -> RP-Nonce
        String initReq = "GET /sie/ps5/rp/sess/init HTTP/1.1\r\n"
                + "Host: " + target + ":" + port + "\r\n"
                + "User-Agent: remoteplay Windows\r\n"
                + "Connection: close\r\n"
                + "Content-Length: 0\r\n"
                + "RP-Registkey: " + bytesToHex(regPlain.getBytes(StandardCharsets.US_ASCII)) + "\r\n"
                + "Rp-Version: 1.0\r\n\r\n";

        HttpHead initHead;
        try (Socket initTcp = new Socket()) {
            initTcp.connect(new InetSocketAddress(target, port), safeTimeout);
            initTcp.setSoTimeout(safeTimeout);
            OutputStream os = initTcp.getOutputStream();
            os.write(initReq.getBytes(StandardCharsets.US_ASCII));
            os.flush();
            initHead = readHttpResponseHead(initTcp.getInputStream());
        }
        if (initHead.statusCode != 200) {
            throw new IllegalStateException("PS5 会话初始化失败 (HTTP " + initHead.statusCode + "): "
                    + formatRpReason(initHead.headers.get("rp-application-reason")));
        }
        String nonceB64 = initHead.headers.get("rp-nonce");
        if (nonceB64 == null || nonceB64.trim().isEmpty()) {
            throw new IllegalStateException("PS5 sess/init 响应缺少 RP-Nonce");
        }
        byte[] nonce = base64Decode(nonceB64.trim());
        if (nonce.length != 16) {
            throw new IllegalStateException("RP-Nonce 长度异常: " + nonce.length);
        }

        SessionAuthKeys auth = deriveSessionAuth(nonce, rpKey);
        Thread.sleep(10);

        // Step 2: GET /sie/ps5/rp/sess/ctrl
        byte[] reg16 = new byte[16];
        byte[] regBytes = regPlain.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(regBytes, 0, reg16, 0, Math.min(regBytes.length, 16));

        byte[] did = new byte[32];
        byte[] didPrefix = new byte[] { 0x00, 0x18, 0x00, 0x00, 0x00, 0x07, 0x00, 0x40, 0x00, (byte) 0x80 };
        System.arraycopy(didPrefix, 0, did, 0, didPrefix.length);
        byte[] didRand = new byte[16];
        RANDOM.nextBytes(didRand);
        System.arraycopy(didRand, 0, did, 10, 16);

        String authB64 = base64Encode(aes128Cfb128(reg16, auth.bright, deriveIv(auth.ambassador, 0L), true));
        String didB64 = base64Encode(aes128Cfb128(did, auth.bright, deriveIv(auth.ambassador, 1L), true));
        String osTypeB64 = base64Encode(aes128Cfb128(SESSION_OSTYPE, auth.bright, deriveIv(auth.ambassador, 2L), true));
        String bitrateB64 = base64Encode(aes128Cfb128(new byte[4], auth.bright, deriveIv(auth.ambassador, 3L), true));
        String streamingTypeB64 = base64Encode(aes128Cfb128(new byte[] { 1, 0, 0, 0 }, auth.bright, deriveIv(auth.ambassador, 4L), true));

        String ctrlReq = "GET /sie/ps5/rp/sess/ctrl HTTP/1.1\r\n"
                + "Host: " + target + ":" + port + "\r\n"
                + "User-Agent: remoteplay Windows\r\n"
                + "Connection: keep-alive\r\n"
                + "Content-Length: 0\r\n"
                + "RP-Auth: " + authB64 + "\r\n"
                + "RP-Version: 1.0\r\n"
                + "RP-Did: " + didB64 + "\r\n"
                + "RP-ControllerType: 3\r\n"
                + "RP-ClientType: 11\r\n"
                + "RP-OSType: " + osTypeB64 + "\r\n"
                + "RP-ConPath: 1\r\n"
                + "RP-PadProcNo: 3\r\n"
                + "RP-StartBitrate: " + bitrateB64 + "\r\n"
                + "RP-StreamingType: " + streamingTypeB64 + "\r\n\r\n";

        boolean gotoBedSent = false;
        try (Socket ctrlTcp = new Socket()) {
            ctrlTcp.connect(new InetSocketAddress(target, port), safeTimeout);
            ctrlTcp.setSoTimeout(500);
            OutputStream os = ctrlTcp.getOutputStream();
            InputStream is = ctrlTcp.getInputStream();
            os.write(ctrlReq.getBytes(StandardCharsets.US_ASCII));
            os.flush();

            HttpHead ctrlHead = readHttpResponseHead(is);
            if (ctrlHead.statusCode != 200) {
                throw new IllegalStateException("PS5 控制通道建立失败 (HTTP " + ctrlHead.statusCode + "): "
                        + formatRpReason(ctrlHead.headers.get("rp-application-reason")));
            }
            long remoteCounter = 0L;
            String stB64 = ctrlHead.headers.get("rp-server-type");
            if (stB64 != null && !stB64.trim().isEmpty()) {
                try {
                    byte[] stBytes = base64Decode(stB64.trim());
                    if (stBytes.length == 16) {
                        aes128Cfb128(stBytes, auth.bright, deriveIv(auth.ambassador, remoteCounter), false);
                        remoteCounter++;
                    }
                } catch (Exception ignored) {
                }
            }

            ByteArrayOutputStream recv = new ByteArrayOutputStream();
            if (ctrlHead.trailing.length > 0) {
                recv.write(ctrlHead.trailing);
            }
            long deadline = System.currentTimeMillis() + safeTimeout;
            byte[] chunk = new byte[2048];
            while (System.currentTimeMillis() < deadline) {
                byte[] buf = recv.toByteArray();
                int off = 0;
                while (buf.length - off >= 8) {
                    int payloadLen = ((buf[off] & 0xff) << 24)
                            | ((buf[off + 1] & 0xff) << 16)
                            | ((buf[off + 2] & 0xff) << 8)
                            | (buf[off + 3] & 0xff);
                    int msgType = ((buf[off + 4] & 0xff) << 8) | (buf[off + 5] & 0xff);
                    if (payloadLen < 0 || payloadLen > 65536) {
                        throw new IllegalStateException("PS5 控制消息长度异常: " + payloadLen);
                    }
                    if (buf.length - off < 8 + payloadLen) {
                        break;
                    }
                    byte[] payload = Arrays.copyOfRange(buf, off + 8, off + 8 + payloadLen);
                    off += 8 + payloadLen;
                    if (payloadLen > 0) {
                        aes128Cfb128(payload, auth.bright, deriveIv(auth.ambassador, remoteCounter), false);
                        remoteCounter++;
                    }
                    if (msgType == CTRL_MSG_HEARTBEAT_REQ) {
                        os.write(buildCtrlFrame(CTRL_MSG_HEARTBEAT_REP, null));
                        os.flush();
                    } else if (msgType == CTRL_MSG_LOGIN_PIN_REQ) {
                        throw new IllegalStateException("PS5 开启了登录密码锁定，暂不支持自动进入待机");
                    } else if (msgType == CTRL_MSG_SESSION_ID) {
                        os.write(buildCtrlFrame(CTRL_MSG_GOTO_BED, null));
                        os.flush();
                        gotoBedSent = true;
                        Thread.sleep(350);
                        return;
                    }
                }
                if (off > 0) {
                    int remain = buf.length - off;
                    recv.reset();
                    if (remain > 0) {
                        recv.write(buf, off, remain);
                    }
                }
                try {
                    int n = is.read(chunk);
                    if (n < 0) {
                        if (gotoBedSent) return;
                        throw new IllegalStateException("PS5 在返回会话 ID 前关闭了控制连接");
                    }
                    if (n > 0) {
                        recv.write(chunk, 0, n);
                    }
                } catch (SocketTimeoutException ignored) {
                }
            }
        }
        if (!gotoBedSent) {
            throw new IllegalStateException("等待 PS5 会话确认超时，未能发送待机指令");
        }
    }

    private static int indexOfHeaderEnd(byte[] buf) {
        for (int i = 0; i + 3 < buf.length; i++) {
            if (buf[i] == '\r' && buf[i + 1] == '\n' && buf[i + 2] == '\r' && buf[i + 3] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private static Map<String, String> parseHttpHeaders(byte[] raw) {
        Map<String, String> map = new LinkedHashMap<>();
        String text = new String(raw, StandardCharsets.UTF_8);
        for (String line : text.split("\r?\n")) {
            int idx = line.indexOf(':');
            if (idx <= 0) continue;
            map.put(
                    line.substring(0, idx).trim().toLowerCase(Locale.US),
                    line.substring(idx + 1).trim()
            );
        }
        return map;
    }

    static byte[] hexToBytes(String hex) {
        String s = hex.trim();
        if ((s.length() & 1) != 0) {
            throw new IllegalArgumentException("odd hex length");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("invalid hex char");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    static String bytesToHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        char[] hex = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0f];
        }
        return new String(out);
    }

    static String base64Encode(byte[] data) {
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xff;
            int b1 = i < data.length ? (data[i++] & 0xff) : -1;
            int b2 = i < data.length ? (data[i++] & 0xff) : -1;
            sb.append(B64_CHARS[b0 >>> 2]);
            sb.append(B64_CHARS[((b0 & 0x03) << 4) | (b1 >= 0 ? (b1 >>> 4) : 0)]);
            sb.append(b1 >= 0 ? B64_CHARS[((b1 & 0x0f) << 2) | (b2 >= 0 ? (b2 >>> 6) : 0)] : '=');
            sb.append(b2 >= 0 ? B64_CHARS[b2 & 0x3f] : '=');
        }
        return sb.toString();
    }

    static byte[] base64Decode(String s) {
        String clean = s.replaceAll("\\s+", "");
        if (clean.isEmpty()) return new byte[0];
        if ((clean.length() & 3) != 0) {
            throw new IllegalArgumentException("invalid base64 length");
        }
        int pad = 0;
        if (clean.endsWith("==")) pad = 2;
        else if (clean.endsWith("=")) pad = 1;
        byte[] out = new byte[(clean.length() / 4) * 3 - pad];
        int o = 0;
        for (int i = 0; i < clean.length(); i += 4) {
            int c0 = b64Val(clean.charAt(i));
            int c1 = b64Val(clean.charAt(i + 1));
            int c2 = clean.charAt(i + 2) == '=' ? 0 : b64Val(clean.charAt(i + 2));
            int c3 = clean.charAt(i + 3) == '=' ? 0 : b64Val(clean.charAt(i + 3));
            out[o++] = (byte) ((c0 << 2) | (c1 >>> 4));
            if (o < out.length) out[o++] = (byte) (((c1 & 0x0f) << 4) | (c2 >>> 2));
            if (o < out.length) out[o++] = (byte) (((c2 & 0x03) << 6) | c3);
        }
        return out;
    }

    private static int b64Val(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+') return 62;
        if (c == '/') return 63;
        throw new IllegalArgumentException("invalid base64 char: " + c);
    }
}
