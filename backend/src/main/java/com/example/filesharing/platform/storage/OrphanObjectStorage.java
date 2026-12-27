package com.example.filesharing.platform.storage;

/**
 * Separately authorized reconciler. Never accepts an unbounded bucket listing.
 */
public interface OrphanObjectStorage {
    void deleteAllVersionsOfExactKey(String key);
}
