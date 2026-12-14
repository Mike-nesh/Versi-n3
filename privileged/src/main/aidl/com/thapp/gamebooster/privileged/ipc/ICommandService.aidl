package com.thapp.gamebooster.privileged.ipc;

interface ICommandService {
    String[] execute(in byte[] command, long timeoutMillis) = 0;
    void destroy() = 16777114;
}
