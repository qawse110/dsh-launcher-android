package com.dsh.launcher.core

/**
 * 启动流程的单 owner 闸门。
 *
 * 除了互斥，还必须能回答“占着闸门的线程是否还活着”：线程创建失败或
 * 极端情况下 owner 未走 finally 就终止时，不能让整个进程永久卡在 busy。
 * release 只接受当前 owner，避免过期线程误清新主人的占用。
 */
internal class FlowGate {
    private val lock = Any()
    private var starting = false
    private var owner: Thread? = null

    /** 受理一次启动；上一个 owner 已终止但未 release 时自动回收。 */
    fun tryAcquire(): Boolean = synchronized(lock) {
        val current = owner
        if (starting || (current != null && current.state != Thread.State.TERMINATED)) return false
        owner = null
        starting = true
        true
    }

    /** 在 start() 之前绑定 worker；即使尚未真正启动（NEW）也计为占用。 */
    fun attach(worker: Thread) = synchronized(lock) {
        check(starting) { "FlowGate not acquired" }
        owner = worker
        starting = false
    }

    /** 线程对象都创建/启动不了时，撤销本次受理。 */
    fun abortAcquire() = synchronized(lock) {
        if (starting) starting = false
    }

    /** 仅当前 owner 可以释放。 */
    fun release(worker: Thread) = synchronized(lock) {
        if (owner === worker) {
            owner = null
            starting = false
        }
    }

    fun isBusy(): Boolean = synchronized(lock) {
        if (starting) return true
        val current = owner ?: return false
        current.state != Thread.State.TERMINATED
    }
}
