package com.gamelist.guardian.core;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 单实例锁：通过锁文件防止双击两次启动两个守护程序抢着管同一个 FK。
 */
public final class SingleInstanceLock {

    private final FileChannel channel;
    private final FileLock lock;

    private SingleInstanceLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * 获取锁；若已有另一个守护实例持有锁则返回 null。
     */
    public static SingleInstanceLock acquire(Path lockFile) {
        try {
            FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                channel.close();
                return null;
            }
            return new SingleInstanceLock(channel, lock);
        } catch (Exception e) {
            return null;
        }
    }

    public void release() {
        try {
            if (lock != null && lock.isValid()) {
                lock.release();
            }
        } catch (Exception ignored) {
        }
        try {
            channel.close();
        } catch (Exception ignored) {
        }
    }
}
