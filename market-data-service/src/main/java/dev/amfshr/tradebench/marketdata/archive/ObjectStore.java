package dev.amfshr.tradebench.marketdata.archive;

import java.nio.file.Path;

import org.jspecify.annotations.Nullable;

/** Where an archived file goes: a bucket over the S3 protocol in production (E1-T6 nod ruling 1). */
public interface ObjectStore {

    /** Put {@code file} at {@code key}, replacing whatever was there; fails unless the bytes landed. */
    void put(String key, Path file, String sha256) throws Exception;

    /** Copy the object at {@code from} to {@code to}, inside the bucket — nothing downloaded (E10-T9's move). */
    void copy(String from, String to) throws Exception;

    /** The SHA-256 of the bytes stored at {@code key}, lower-case hex — read back, never taken on trust — or null if
     * nothing is stored there. */
    @Nullable String sha256(String key) throws Exception;
}
