package com.eratw.port.android.async

import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.async.JobSystem
import com.kotera.port.core.async.SystemEngineClock
import com.kotera.port.core.async.VmMailbox
import com.kotera.port.core.fn.EmDataNames
import com.kotera.port.core.host.NoopConsoleSink
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.save.EmSaveSets
import com.kotera.port.core.save.FileSystemOps
import com.kotera.port.core.save.SaveCapture
import com.kotera.port.core.save.SaveCodec
import com.kotera.port.core.save.SaveConfig
import com.kotera.port.core.save.SaveFileIo
import com.kotera.port.core.vars.CharacterTemplate
import com.kotera.port.core.vars.VariableStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 异步存档管线的**结构**单测（不看墙钟）：
 *
 * 1. VM 线程只序列化、写盘在 io 单线程；
 * 2. 落盘可观测状态：正式档字节 == snapshot、二次写旧档转 .bak、无 .tmp 残留；
 * 3. quiesce=false 时目录零新文件、snapshot 不被调用、回调 QuiesceRejected；
 * 4. rename 必失败（目标是已存在目录）时 Failed、原档不动、无 .bak/.tmp；
 * 5. snapshot 抛异常时 SnapshotFailed 且零 IO 提交；
 * 6. [SaveSnapshot] 字节 == 公开物化路 `SaveCapture.normal/global` + `SaveCodec.write`，
 *    且普通档 == 同步 `FileSystemOps.saveData` 经内存 [SaveFileIo] 捕获的字节；
 * 7. 构造注入 [AsyncSaveSnapshotProducer] 后两参重载免传 lambda 成功；
 * 8. 未注入 producer 时两参重载走 SnapshotFailed、零落盘。
 *
 * 注：`AtomicFile.write` 内部步骤的真实顺序是 **tmp 写+fsync → 旧档复制 .bak → rename**
 * （platform/.../AtomicFile.kt:65-100），tmp/fsync/rename/bak 的原语顺序由
 * `platform` 模块 `AtomicFileTest` 钉死；本类在管线层断言可观测的目录快照与结局。
 */
class AsyncSavePipelineStructureTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var runtime: EngineAsyncRuntime

    @Before
    fun setUp() {
        // quiesce 的截止闸以 clock 为轴；VirtualClock 不自行前进会使 grace 永不截止，故用真实时钟。
        runtime = EngineAsyncRuntime(
            clock = SystemEngineClock(),
            jobs = JobSystem(computeThreads = 1),
            mailbox = VmMailbox(),
        )
    }

    @After
    fun tearDown() {
        runtime.close()
    }

    private class TestContext(override val generation: Long) : VmApplyContext {
        override val console = NoopConsoleSink
        override val store = VariableStore()
    }

    private fun pumpMailbox(generation: Long = 1L): Int =
        runtime.pumpFrame(budgetMs = 2L, ctx = TestContext(generation))

    // ------------------------------------------------------------------
    // 1. 线程归属：snapshot 在调用线程（VM 模拟线程）同步跑，写盘在另一个 io 线程
    // ------------------------------------------------------------------

    @Test
    fun `snapshot 在调用线程同步执行而写盘在 io 单线程`() {
        val target = File(tempFolder.root, "save.sav")
        val callerThread = Thread.currentThread()
        var snapshotThread: Thread? = null
        var ioThread: Thread? = null
        val pipeline = AsyncSavePipeline(runtime, generationProvider = { 1L })

        val immediate = pipeline.requestSave(
            target = target,
            snapshot = {
                snapshotThread = Thread.currentThread()
                byteArrayOf(7, 8, 9)
            },
        )
        assertEquals(AsyncSaveOutcome.Dispatched, immediate)

        // JobSystem 的 io 池是单线程（JobSystem.kt:62-63 newSingleThreadExecutor）；
        // 向同一池提交标记任务，其执行线程即本次 AtomicFile 写盘线程（FIFO 排在存档任务后）。
        runtime.jobs.submitIo(1L) { ioThread = Thread.currentThread() }
        assertTrue(runtime.jobs.awaitIdle(2000))
        pumpMailbox(1L)

        assertTrue("snapshot 必须在调用 requestSave 的线程（VM 模拟线程）上执行", snapshotThread === callerThread)
        assertTrue("io 写盘必须在另一个线程", ioThread !== callerThread)
        assertTrue("io 线程名应为 kotera-io，实得 ${ioThread?.name}", ioThread?.name?.startsWith("kotera-io") == true)
        assertTrue(target.isFile)
    }

    // ------------------------------------------------------------------
    // 2. 落盘顺序的可观测结构：正式档字节、旧档 .bak、无 tmp 残留、目录快照
    // ------------------------------------------------------------------

    @Test
    fun `两次存档后正式档为新字节旧档转 bak 且无 tmp 残留`() {
        val target = File(tempFolder.root, "save.sav")
        val pipeline = AsyncSavePipeline(runtime, generationProvider = { 1L })

        val firstBytes = byteArrayOf(1, 2, 3, 4)
        val firstDone = mutableListOf<AsyncSaveOutcome>()
        val first = pipeline.requestSave(target, snapshot = { firstBytes }) { firstDone.add(it) }
        assertEquals(AsyncSaveOutcome.Dispatched, first)
        assertTrue(runtime.jobs.awaitIdle(2000))
        pumpMailbox(1L)

        // 第一次写：无旧档 ⇒ 无 .bak，目录里只有正式档。
        assertTrue(target.isFile)
        assertArrayEquals(firstBytes, target.readBytes())
        assertEquals(listOf("save.sav"), tempFolder.root.listFiles()!!.map { it.name }.sorted())
        val firstOutcome = firstDone.single()
        assertTrue(firstOutcome is AsyncSaveOutcome.Success)
        assertNull((firstOutcome as AsyncSaveOutcome.Success).backup)

        // 第二次覆盖写：旧档复制成 .bak，正式档是新字节，tmp 已被 rename 清掉。
        val secondBytes = byteArrayOf(9, 8, 7, 6, 5)
        val secondDone = mutableListOf<AsyncSaveOutcome>()
        val second = pipeline.requestSave(target, snapshot = { secondBytes }) { secondDone.add(it) }
        assertEquals(AsyncSaveOutcome.Dispatched, second)
        assertTrue(runtime.jobs.awaitIdle(2000))
        pumpMailbox(1L)

        assertArrayEquals(secondBytes, target.readBytes())
        val backup = File(tempFolder.root, "save.sav.bak")
        assertTrue("旧档必须转成 .bak", backup.isFile)
        assertArrayEquals(firstBytes, backup.readBytes())
        assertEquals(
            listOf("save.sav", "save.sav.bak"),
            tempFolder.root.listFiles()!!.map { it.name }.sorted(),
        )
        val secondOutcome = secondDone.single()
        assertTrue(secondOutcome is AsyncSaveOutcome.Success)
        assertEquals(backup, (secondOutcome as AsyncSaveOutcome.Success).backup)
    }

    // ------------------------------------------------------------------
    // 3. quiesce=false：零落盘（含 .tmp）、snapshot 不调用、回调 QuiesceRejected
    // ------------------------------------------------------------------

    @Test
    fun `quiesce 拒绝时目录零新文件且 snapshot 不被调用`() {
        // 占住 io 单线程制造在飞任务，使 quiesce 的 awaitIdle(grace) 超时返回 false。
        val blocker = runtime.jobs.submitIo(1L) { Thread.sleep(800) }
        Thread.sleep(50)
        val target = File(tempFolder.root, "save.sav")
        var snapshotCalled = false
        val outcomes = mutableListOf<AsyncSaveOutcome>()
        val pipeline = AsyncSavePipeline(
            runtime = runtime,
            generationProvider = { 1L },
            quiesceGraceMs = 50L,
        )

        val immediate = pipeline.requestSave(
            target = target,
            snapshot = { snapshotCalled = true; byteArrayOf(1) },
            onDone = { outcomes.add(it) },
        )

        assertTrue(immediate is AsyncSaveOutcome.QuiesceRejected)
        assertFalse(snapshotCalled)
        assertTrue("quiesce 失败目录内不得出现任何文件（含 .tmp/.bak）", tempFolder.root.listFiles()!!.isEmpty())
        assertTrue(outcomes.single() is AsyncSaveOutcome.QuiesceRejected)
        blocker.cancel()
    }

    // ------------------------------------------------------------------
    // 4. rename 必失败（目标是已存在目录）：Failed、原档不动、无 .bak/.tmp
    // ------------------------------------------------------------------

    @Test
    fun `rename 失败时 Failed 且目标目录原样保留无 bak 无 tmp`() {
        val target = File(tempFolder.root, "save.sav")
        assertTrue("先把目标路径占成目录，AtomicFile rename 必失败", target.mkdir())
        val beforeLastModified = target.lastModified()
        val outcomes = mutableListOf<AsyncSaveOutcome>()
        val pipeline = AsyncSavePipeline(runtime, generationProvider = { 1L })

        val immediate = pipeline.requestSave(
            target = target,
            snapshot = { byteArrayOf(1, 2, 3) },
            onDone = { outcomes.add(it) },
        )
        assertEquals(AsyncSaveOutcome.Dispatched, immediate)
        assertTrue(runtime.jobs.awaitIdle(2000))
        pumpMailbox(1L)

        assertTrue("IO 失败必须经邮箱回调 Failed", outcomes.last() is AsyncSaveOutcome.Failed)
        assertTrue("失败后目标目录仍在", target.isDirectory)
        assertEquals("失败 rename 不得改动目标目录 mtime", beforeLastModified, target.lastModified())
        val names = tempFolder.root.listFiles()!!.map { it.name }
        assertEquals("目录里只剩目标目录本身，不得留 .tmp/.bak", listOf("save.sav"), names)
    }

    // ------------------------------------------------------------------
    // 5. snapshot 抛异常：SnapshotFailed、零 IO 提交、原档不动
    // ------------------------------------------------------------------

    @Test
    fun `snapshot 抛异常时 SnapshotFailed 且零 IO 提交`() {
        val target = File(tempFolder.root, "save.sav")
        val oldBytes = "old-version".toByteArray()
        target.writeBytes(oldBytes)
        val pipeline = AsyncSavePipeline(runtime, generationProvider = { 1L })
        val done = mutableListOf<AsyncSaveOutcome>()

        val immediate = pipeline.requestSave(
            target = target,
            snapshot = { throw IllegalStateException("snapshot boom") },
            onDone = { done.add(it) },
        )

        assertTrue(immediate is AsyncSaveOutcome.SnapshotFailed)
        assertArrayEquals(oldBytes, target.readBytes())
        assertTrue(done.single() is AsyncSaveOutcome.SnapshotFailed)
        assertEquals("snapshot 失败不得提交 IO 任务", 0, runtime.jobs.activeTasks())
        assertEquals(
            listOf("save.sav"),
            tempFolder.root.listFiles()!!.map { it.name }.sorted(),
        )
    }

    // ------------------------------------------------------------------
    // 6. 字节等价：SaveSnapshot == 公开物化路 == 同步 FileSystemOps.saveData
    // ------------------------------------------------------------------

    /** 最小真变量池装置（口径同 core-vm SaveStreamByteIdentityTest.poolStore）。 */
    private fun minimalStore(): VariableStore = VariableStore().apply {
        registerTemplate(CharacterTemplate(no = 1, name = "Alice", callname = "Alice", maxbase = mapOf(0 to 10L)))
        registerTemplate(CharacterTemplate(no = 2, name = "Reimu", callname = "Reimu", maxbase = mapOf(0 to 10L)))
        addCharacter(1L)
        addCharacter(2L)
        writeInt("DAY", longArrayOf(0L), 7L)
        writeInt("MONEY", longArrayOf(0L), 1234L)
        writeInt("DA", longArrayOf(7, 3), 13L)
        writeInt("TA", longArrayOf(97, 3, 5), 11L)
        writeStr("SAVESTR", longArrayOf(2), "第二格")
    }

    /** 只捕获字节、不落盘的存档 IO 假体（复刻同步 FileSystemOps 的写入口）。 */
    private class CapturingSaveIo : SaveFileIo {
        val writes = LinkedHashMap<String, ByteArray>()
        override fun exists(path: String): Boolean = writes.containsKey(path)
        override fun read(path: String): ByteArray? = writes[path]
        override fun write(path: String, bytes: ByteArray): Boolean {
            writes[path] = bytes
            return true
        }
        override fun delete(path: String): Boolean = writes.remove(path) != null
    }

    @Test
    fun `SaveSnapshot 普通档字节等于公开物化路与同步 saveData`() {
        val store = minimalStore()
        val cfg = SaveConfig.KOTERA
        val text = "异步存档字节等价"

        val asyncBytes = SaveSnapshot.produce(
            store,
            SaveSnapshotKind.NORMAL,
            SaveSnapshotOptions(text = text, config = cfg),
        )

        //  oracle A：公开物化入口 SaveCapture.normal + SaveCodec.write（内部即 emitNormal 生产段）。
        val materialized = SaveCodec.write(
            SaveCapture.normal(store, text, compressed = true, emData = EmDataNames.EMPTY),
            store.registry,
            cfg,
        )
        assertArrayEquals("异步生产者必须与 SaveCapture.normal 物化路逐字节一致", materialized, asyncBytes)

        // oracle B：同步存档既有实现 FileSystemOps.saveData（内部走 emitNormal 流式生产路）。
        val io = CapturingSaveIo()
        val ops = FileSystemOps(store = store, io = io, config = cfg, emSets = EmSaveSets.EMPTY)
        val saved = ops.saveData(1, text)
        assertTrue("同步 saveData 必须返回 true", saved)
        val syncBytes = io.writes.values.single()
        assertArrayEquals("异步生产者必须与同步 FileSystemOps.saveData 逐字节一致", syncBytes, asyncBytes)
    }

    @Test
    fun `SaveSnapshot 全局档字节等于公开物化路与同步 saveGlobal`() {
        val store = minimalStore()
        val cfg = SaveConfig.KOTERA

        val asyncBytes = SaveSnapshot.produce(
            store,
            SaveSnapshotKind.GLOBAL,
            SaveSnapshotOptions(config = cfg),
        )

        val materialized = SaveCodec.write(
            SaveCapture.global(store, compressed = true, emData = EmDataNames.EMPTY),
            store.registry,
            cfg,
        )
        assertArrayEquals("全局档必须与 SaveCapture.global 物化路逐字节一致", materialized, asyncBytes)

        val io = CapturingSaveIo()
        FileSystemOps(store = store, io = io, config = cfg, emSets = EmSaveSets.EMPTY).saveGlobal()
        val syncBytes = io.writes.values.single()
        assertArrayEquals("全局档必须与同步 FileSystemOps.saveGlobal 逐字节一致", syncBytes, asyncBytes)
    }

    // ------------------------------------------------------------------
    // 7. 构造注入 producer：两参重载免传 lambda，字节来自 producer
    // ------------------------------------------------------------------

    @Test
    fun `注入 producer 后两参重载成功落盘`() {
        val target = File(tempFolder.root, "save.sav")
        val pipeline = AsyncSavePipeline(
            runtime = runtime,
            generationProvider = { 1L },
            snapshotProducer = AsyncSaveSnapshotProducer { byteArrayOf(11, 22, 33) },
        )
        val done = mutableListOf<AsyncSaveOutcome>()

        val immediate = pipeline.requestSave(target) { done.add(it) }
        assertEquals(AsyncSaveOutcome.Dispatched, immediate)
        assertTrue(runtime.jobs.awaitIdle(2000))
        pumpMailbox(1L)

        assertArrayEquals(byteArrayOf(11, 22, 33), target.readBytes())
        assertTrue(done.single() is AsyncSaveOutcome.Success)
    }

    // ------------------------------------------------------------------
    // 8. 未注入 producer：两参重载按 SnapshotFailed 收口、零落盘
    // ------------------------------------------------------------------

    @Test
    fun `未注入 producer 时两参重载 SnapshotFailed 且零落盘`() {
        val target = File(tempFolder.root, "save.sav")
        val pipeline = AsyncSavePipeline(runtime, generationProvider = { 1L })
        val done = mutableListOf<AsyncSaveOutcome>()

        val immediate = pipeline.requestSave(target) { done.add(it) }
        assertTrue(immediate is AsyncSaveOutcome.SnapshotFailed)
        assertFalse(target.exists())
        assertTrue(done.single() is AsyncSaveOutcome.SnapshotFailed)
    }
}
