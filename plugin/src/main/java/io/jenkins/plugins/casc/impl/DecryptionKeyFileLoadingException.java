package io.jenkins.plugins.casc.impl;

import java.security.GeneralSecurityException;

/** Indicates a failure while loading or validating an external decryption key file. */
final class DecryptionKeyFileLoadingException extends GeneralSecurityException {

    DecryptionKeyFileLoadingException(String message) {
        super(message);
    }

    DecryptionKeyFileLoadingException(String message, Throwable cause) {
        super(message, cause);
    }
}
