package com.erd.core.enumeration;

/**
 * Why the lock of an entity was released, as told to the members of its project.
 */
public enum LockReleaseReason {

    USER, DISCONNECTED, IMPORT, EXPIRED;

}
