package com.thapp.gamebooster.binder;

interface IPrivilegedBridge {
    byte[] exchange(in byte[] payload);
    boolean isAvailable();
}
