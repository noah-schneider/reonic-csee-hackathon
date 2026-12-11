package de.pitpath.sitevisit.storage;

public interface ContentStorageService {

    void put(String key, byte[] content, String contentType);

    byte[] get(String key);

    boolean exists(String key);

    void delete(String key);
}
