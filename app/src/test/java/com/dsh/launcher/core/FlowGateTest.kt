package com.dsh.launcher.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 启动闸门必须只允许一个活着的主人，并且主人异常消失后能自愈。 */
class FlowGateTest {

    @Test fun `占用时拒绝第二个启动且错误 owner 不能释放`() {
        val gate = FlowGate()
        assertTrue(gate.tryAcquire())
        assertTrue(gate.isBusy())
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val worker = Thread({ entered.countDown(); finish.await(2, TimeUnit.SECONDS) }, "gate-owner")
        gate.attach(worker)
        worker.start()
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        assertFalse(gate.tryAcquire())
        gate.release(Thread.currentThread())
        assertTrue("非 owner 不得清掉占用", gate.isBusy())
        gate.release(worker)
        assertFalse(gate.isBusy())
        assertTrue("正常释放后可立即重试", gate.tryAcquire())
        gate.abortAcquire()
        finish.countDown()
        worker.join(2_000)
    }

    @Test fun `owner 异常终止未释放时下一次启动自动回收`() {
        val gate = FlowGate()
        assertTrue(gate.tryAcquire())
        val done = CountDownLatch(1)
        val worker = Thread({ done.countDown() }, "gate-dies")
        gate.attach(worker)
        worker.start()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        worker.join(2_000)
        assertFalse("已终止线程不能永久占着 busy", gate.isBusy())
        assertTrue(gate.tryAcquire())
        gate.abortAcquire()
    }

    @Test fun `线程未启动或启动失败可撤销占用`() {
        val gate = FlowGate()
        assertTrue(gate.tryAcquire())
        val unstarted = Thread({}, "never-started")
        gate.attach(unstarted)
        assertTrue("NEW 线程在 start 之前也算占用", gate.isBusy())
        assertFalse(gate.tryAcquire())
        gate.release(unstarted)
        assertFalse(gate.isBusy())
        assertTrue(gate.tryAcquire())
        gate.abortAcquire()
        assertFalse(gate.isBusy())
    }
}
