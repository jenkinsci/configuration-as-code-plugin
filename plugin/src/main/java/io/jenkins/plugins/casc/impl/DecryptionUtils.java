package io.jenkins.plugins.casc.impl;

import static java.nio.ByteBuffer.wrap;
import static java.nio.charset.CodingErrorAction.REPORT;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.security.GeneralSecurityException;

/** Shared decoding utilities for decryption engines. */
final class DecryptionUtils {

    private DecryptionUtils() {}

    static String decodeUtf8(byte[] bytes, String errorMessage) throws GeneralSecurityException {
        CharsetDecoder decoder = UTF_8.newDecoder().onMalformedInput(REPORT).onUnmappableCharacter(REPORT);
        try {
            return decoder.decode(wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new GeneralSecurityException(errorMessage, e);
        }
    }
}
