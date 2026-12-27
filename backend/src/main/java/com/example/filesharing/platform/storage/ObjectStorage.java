package com.example.filesharing.platform.storage;

import java.io.InputStream;
import java.util.UUID;

/**
 * Storage is private. Callers must authorize tenant access and validate scan
 * state.
 */
public interface ObjectStorage {
    record StoredObject(String key, String versionId) {
    }

    StoredObject put(UUID organizationId, InputStream data, long size, String contentType);

    StoredObject put(String key, InputStream data, long size, String contentType);

    InputStream read(StoredObject object);

    void delete(StoredObject object);
}
