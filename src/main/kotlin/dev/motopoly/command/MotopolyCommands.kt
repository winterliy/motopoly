package dev.motopoly.command

import com.sk89q.worldedit.IncompleteRegionException
import com.sk89q.worldedit.LocalSession
import com.sk89q.worldedit.WorldEdit
import com.sk89q.worldedit.bukkit.BukkitAdapter
import com.sk89q.worldedit.function.operation.Operations
import com.sk89q.worldedit.math.BlockVector3
import com.sk89q.worldedit.regions.CuboidRegion
import com.sk89q.worldedit.util.SideEffectSet
import dev.motopoly.MotopolyPlugin
import dev.motopoly.Settings
import dev.motopoly.msg
import dev.motopoly.terrain.GenerateParams
import dev.motopoly.terrain.Sol
import dev.motopoly.terrain.TerrainGenerator
import dev.motopoly.terrain.TerrainStats
import dev.motopoly.world.ChangeSet
import dev.motopoly.world.Generation
import dev.motopoly.world.SurfaceScanner
import dev.motopoly.world.VanillaBlend
import dev.motopoly.world.VanillaTerrain
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.CompletableFuture

private const val BLUR_PASSES = 2
private val SETTINGS = listOf("distance", "round", "rough", "step", "widen")

/** `//g`, `//sol`, `//con`, `//info` on the WorldEdit selection, plus `/motopoly help|reload`. */
class MotopolyCommands(private val plugin: MotopolyPlugin) : Listener {
    private val busy = HashSet<UUID>()
    private fun key(name: String) = NamespacedKey(plugin, name)

    fun register() {
        add("/g", "Motopoly 지형 생성") { p, args -> generate(p, args.getOrNull(0)) }
        add("/sol", "Motopoly 생성 방식", { available().map { it.id() } }) { p, args -> sol(p, args.getOrNull(0)) }
        add("/con", "Motopoly 생성 설정", { args -> if (args.size == 1) SETTINGS else emptyList() }) { p, args ->
            config(p, args.getOrNull(0), args.getOrNull(1))
        }
        add("/info", "Motopoly 지형 분석") { p, _ -> info(p) }
        plugin.getCommand("motopoly")!!.setExecutor { sender, _, _, args ->
            if (args.firstOrNull().equals("reload", ignoreCase = true)) {
                plugin.loadSettings()
                sender.msg("<green>설정을 다시 불러왔어요.")
            } else {
                help(sender)
            }
            true
        }
    }

    private fun add(
        name: String, description: String,
        complete: (List<String>) -> List<String> = { emptyList() },
        run: (Player, List<String>) -> Unit,
    ) {
        val command = object : Command(name, description, "/$name", emptyList()) {
            override fun execute(sender: CommandSender, label: String, args: Array<out String>): Boolean {
                if (!testPermission(sender)) return true
                if (sender !is Player) sender.msg("<red>플레이어만 쓸 수 있어요.") else run(sender, args.toList())
                return true
            }

            override fun tabComplete(sender: CommandSender, alias: String, args: Array<out String>): List<String> =
                complete(args.toList()).filter { it.startsWith(args.lastOrNull().orEmpty().lowercase()) }
        }
        command.permission = "motopoly.use"
        Bukkit.getCommandMap().register("motopoly", command)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        // Without our permission, //g stays WorldEdit's.
        if (!event.player.hasPermission("motopoly.use")) return
        CommandRewrite.rewrite(event.message)?.let { event.message = it }
    }

    private fun help(sender: CommandSender) = sender.msg(
        """
        <gold>사용 순서</gold>
        <yellow>1.</yellow> WorldEdit <yellow>//wand</yellow>, <yellow>//pos1</yellow>, <yellow>//pos2</yellow>로 구역 선택
        <yellow>2.</yellow> <yellow>//g [y]</yellow> <gray>지형 생성. y를 주면 그 높이의 평지, 없으면 두 지점의 Y 범위
        <yellow>3.</yellow> <yellow>//undo</yellow>, <yellow>//redo</yellow> <gray>되돌리기
        <yellow>//sol <1|2|beta|legacy></yellow> <gray>생성 방식 (1 블렌딩, 2 블렌딩+침식, beta 바닐라 우선, legacy 3.1.0)
        <yellow>//con <distance|round|rough|step|widen> [값]</yellow> <gray>설정, 값을 빼면 기본값
        <yellow>//info</yellow> <gray>지형 분석. WorldEdit의 수식 생성은 //gen, //generate
        """.trimIndent()
    )

    private fun available() = Sol.values().toList()

    private fun solOf(player: Player): Sol =
        player.persistentDataContainer.get(key("sol"), PersistentDataType.STRING)
            ?.let { Sol.of(it) } ?: Sol.BLEND

    private fun sol(player: Player, value: String?) {
        val names = available().joinToString("|") { it.id() }
        if (value == null) {
            player.msg("<white>현재 생성 방식: <aqua>${solOf(player).id()}</aqua> <gray>(//sol <$names>)")
            return
        }
        val chosen = Sol.of(value)?.takeIf { it in available() } ?: run {
            player.msg("<red>생성 방식은 $names 중 하나예요.")
            return
        }
        player.persistentDataContainer.set(key("sol"), PersistentDataType.STRING, chosen.id())
        player.msg("<green>생성 방식: <aqua>${chosen.id()}</aqua>")
    }

    private fun distanceOf(p: Player) = p.persistentDataContainer.get(key("distance"), PersistentDataType.INTEGER)
        ?: p.persistentDataContainer.get(key("smooth"), PersistentDataType.INTEGER)
        ?: plugin.settings.defaultDistance
    private fun roundOf(p: Player) =
        p.persistentDataContainer.get(key("round"), PersistentDataType.INTEGER) ?: plugin.settings.defaultRound
    private fun roughOf(p: Player) =
        p.persistentDataContainer.get(key("rough"), PersistentDataType.DOUBLE) ?: plugin.settings.defaultRough
    private fun stepOf(p: Player) =
        p.persistentDataContainer.get(key("step"), PersistentDataType.INTEGER) ?: plugin.settings.maxStep.toInt()

    private fun widenOf(player: Player) =
        player.persistentDataContainer.get(key("widen"), PersistentDataType.BOOLEAN) ?: false

    private fun config(player: Player, name: String?, value: String?) {
        val setting = name?.lowercase()
        if (setting == null) {
            val rough = roughOf(player).let { if (it.isNaN()) "auto" else it.toString() }
            player.msg(
                "<white>distance <aqua>${distanceOf(player)}</aqua>, round <aqua>${roundOf(player)}</aqua>, " +
                    "rough <aqua>$rough</aqua>, step <aqua>${stepOf(player)}</aqua>, widen <aqua>${widenOf(player)}</aqua> <gray>(//con <항목> [값])"
            )
            return
        }
        if (setting !in SETTINGS) {
            player.msg("<red>설정 항목은 ${SETTINGS.joinToString(", ")} 중 하나예요.")
            return
        }
        val data = player.persistentDataContainer
        if (value == null) {
            data.remove(key(setting))
            if (setting == "distance") data.remove(key("smooth"))
            player.msg("<green>$setting 값을 기본값으로 되돌렸어요.")
            return
        }
        if (setting == "widen") {
            val on = value.toBooleanStrictOrNull() ?: run {
                player.msg("<red>widen은 true 또는 false예요.")
                return
            }
            data.set(key(setting), PersistentDataType.BOOLEAN, on)
        } else if (setting == "rough") {
            val rough = Settings.parseRough(value)?.takeIf { it.isNaN() || it <= 16 } ?: run {
                player.msg("<red>rough는 auto 또는 0~16 사이 숫자예요.")
                return
            }
            data.set(key(setting), PersistentDataType.DOUBLE, rough)
        } else {
            val max = when (setting) {
                "distance" -> 64
                "round" -> 100
                else -> 16
            }
            val n = value.toIntOrNull()?.takeIf { it in 0..max } ?: run {
                player.msg("<red>$setting 값은 0~$max 사이 정수예요.")
                return
            }
            data.set(key(setting), PersistentDataType.INTEGER, n)
        }
        player.msg("<green>$setting: <aqua>$value</aqua>")
    }

    private class Selected(val session: LocalSession, val region: CuboidRegion)

    /** The player's WorldEdit selection in their world, or null after telling them why not. */
    private fun selection(player: Player): Selected? {
        val session = WorldEdit.getInstance().sessionManager.get(BukkitAdapter.adapt(player))
        val region = try {
            session.getSelection(BukkitAdapter.adapt(player.world))
        } catch (e: IncompleteRegionException) {
            player.msg("<red>WorldEdit으로 두 지점을 먼저 선택해 주세요. <gray>(//wand, //pos1, //pos2)")
            return null
        }
        if (region !is CuboidRegion) {
            player.msg("<red>직육면체 선택만 지원해요. <gray>(//sel cuboid)")
            return null
        }
        val columns = region.width.toLong() * region.length
        if (columns > plugin.settings.maxColumns) {
            player.msg("<red>영역이 너무 커요: ${columns}칸 (최대 ${plugin.settings.maxColumns}칸)")
            return null
        }
        if (player.uniqueId in busy) {
            player.msg("<red>이전 작업이 아직 진행 중이에요.")
            return null
        }
        // The session hands out its live region object; keep our own copy.
        return Selected(session, region.clone())
    }

    private fun generate(player: Player, yArg: String?) {
        val selected = selection(player) ?: return
        val region = selected.region
        val world = player.world
        val minY = world.minHeight + 1
        val maxY = world.maxHeight - 2
        val level = yArg?.let {
            it.toIntOrNull() ?: run {
                player.msg("<red>y는 정수예요.")
                return
            }
        }
        val sol = solOf(player)
        if (sol == Sol.BETA) player.msg("<gray>beta는 시드의 바닐라 지형을 생성해요. Y, round, rough, step 설정은 쓰지 않아요.")
        val low = level ?: region.minimumPoint.y()
        val high = level ?: region.maximumPoint.y()
        if (sol != Sol.BETA && (low < minY || high > maxY)) {
            player.msg("<red>Y는 $minY~$maxY 사이여야 해요. <gray>(지금 $low~$high)")
            return
        }
        val settings = plugin.settings
        val distance = distanceOf(player)
        val autoWidth = widenOf(player)
        val rough = roughOf(player)
        val step = stepOf(player).toDouble()
        val round = roundOf(player)
        val seed = world.seed
        fun paramsFor(width: Int) =
            GenerateParams(low, high, rough, settings.scale, width, BLUR_PASSES, step, seed, minY, maxY, round)
        // The band plus a fixed ring beyond it that holds the band's outer end.
        fun scan(width: Int) = SurfaceScanner.scan(world, region, width + settings.analysisMargin, plugin.async)
        // Blend modes widen the band to fit the climb, which takes a second, wider look.
        val widened = scan(distance).thenCompose { grid ->
            val around = TerrainStats.ofBand(grid.heights, grid.width, grid.depth, grid.margin)
            val width = if (autoWidth && (sol == Sol.BLEND || sol == Sol.ERODE)) {
                TerrainGenerator.blendWidth(distance, low, high, around)
            } else {
                distance
            }
            if (width == distance) {
                CompletableFuture.completedFuture(grid to distance)
            } else {
                // Chunk loading has to start on the server thread.
                CompletableFuture.supplyAsync({ scan(width) }, plugin.server.scheduler.getMainThreadExecutor(plugin))
                    .thenCompose { it }.thenApply { it to width }
            }
        }
        busy += player.uniqueId
        player.msg("<gray>주변 지형을 분석하고 땅을 설계하는 중...")
        widened.thenApplyAsync({ (grid, width) ->
            val params = paramsFor(width)
            val vanilla = if (sol == Sol.BETA) {
                // Chunks under the selection are "new"; every other scanned chunk is old ground to meet.
                val min = region.minimumPoint
                val max = region.maximumPoint
                val blender = VanillaBlend.around(
                    grid, { cx, cz -> cx in (min.x() shr 4)..(max.x() shr 4) && cz in (min.z() shr 4)..(max.z() shr 4) },
                    grid.world.minHeight shr 4, (grid.world.maxHeight - grid.world.minHeight) shr 4,
                )
                VanillaTerrain.sample(
                    grid.world, grid.originX, grid.originZ, grid.width, grid.depth, plugin.slF4JLogger, blender,
                ) ?: error("바닐라 지형을 계산할 수 없어요. 이 월드에서는 beta를 쓸 수 없어요.")
            } else if (settings.vanillaTerrain) {
                VanillaTerrain.sample(grid.world, grid.originX, grid.originZ, grid.width, grid.depth, plugin.slF4JLogger)
            } else {
                null
            }
            val around = TerrainStats.ofBand(grid.heights, grid.width, grid.depth, grid.margin)
            Triple(around, width, Generation.design(
                grid, vanilla, params, settings.maxFillDepth, settings.copyPlants, settings.beachWidth,
                settings.fillOres, sol,
            ))
        }, plugin.async).whenComplete { result, error ->
            Bukkit.getScheduler().runTask(plugin, Runnable {
                if (error != null) {
                    busy -= player.uniqueId
                    player.msg("<red>생성 실패: ${error.cause?.message ?: error.message}")
                    plugin.slF4JLogger.warn("generate failed", error)
                    return@Runnable
                }
                val (around, width, generation) = result
                if (width > distance) {
                    player.msg("<gray>완만하게 잇도록 연결 지대를 $distance → ${width}블록으로 넓혔어요.")
                }
                val rise = maxOf(high - around.median(), around.median() - low)
                if (sol != Sol.BETA && rise > width * maxOf(1.0, step)) {
                    player.msg("<yellow>주변과 높이 차가 커서 경사가 가팔라져요. <gray>//con distance ${minOf(64, rise)} 를 권장해요.")
                }
                val target = generation.plan.target()
                player.msg(
                    "<white>방식 <aqua>${sol.id()}</aqua>, 지표면 <aqua>${target.min()}~${target.max()}</aqua> " +
                        "<gray>(블록 변경 ${generation.changes.size}개)"
                )
                apply(player, selected.session, world, generation.changes)
            })
        }
    }

    /** Writes through a WorldEdit EditSession, a batch per tick, so `//undo` and `//redo` cover it. */
    private fun apply(player: Player, session: LocalSession, world: World, changes: ChangeSet) {
        val actor = BukkitAdapter.adapt(player)
        val editSession = WorldEdit.getInstance().newEditSessionBuilder()
            .world(BukkitAdapter.adapt(world)).actor(actor).maxBlocks(session.blockChangeLimit).build()
        editSession.setSideEffectApplier(SideEffectSet.none())
        var cursor = 0
        lateinit var task: BukkitTask
        task = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            try {
                val end = minOf(cursor + plugin.settings.blocksPerTick, changes.size)
                changes.forEach(cursor until end) { x, y, z, data ->
                    editSession.setBlock(BlockVector3.at(x, y, z), BukkitAdapter.adapt(data))
                }
                cursor = end
                Operations.completeBlindly(editSession.commit())
                if (cursor >= changes.size) {
                    task.cancel()
                    editSession.close()
                    session.remember(editSession)
                    busy -= player.uniqueId
                    player.msg("<green>땅 생성 완료! <gray>되돌리려면 //undo")
                }
            } catch (failure: Exception) {
                task.cancel()
                busy -= player.uniqueId
                plugin.slF4JLogger.warn("apply failed", failure)
                editSession.close()
                WorldEdit.getInstance().newEditSessionBuilder().world(BukkitAdapter.adapt(world)).build()
                    .use { editSession.undo(it) }
                player.msg("<red>생성 실패, 바꾼 블록은 되돌렸어요: ${failure.message}")
            }
        }, 1L, 1L)
    }

    private fun info(player: Player) {
        val region = selection(player)?.region ?: return
        busy += player.uniqueId
        player.msg("<gray>지형을 분석하는 중...")
        SurfaceScanner.scan(player.world, region, plugin.settings.analysisMargin, plugin.async).thenApply { grid ->
            val m = grid.margin
            TerrainStats.of(grid.innerHeights(), grid.width - 2 * m, grid.depth - 2 * m) to
                TerrainStats.ofBand(grid.surface, grid.width, grid.depth, m)
        }.whenComplete { result, error ->
            Bukkit.getScheduler().runTask(plugin, Runnable {
                busy -= player.uniqueId
                if (error != null) {
                    player.msg("<red>분석 실패: ${error.cause?.message ?: error.message}")
                    plugin.slF4JLogger.warn("info failed", error)
                    return@Runnable
                }
                val (inside, around) = result
                player.msg(
                    """
                    <gold>지형 분석</gold> <gray>${region.width} x ${region.length}
                    <white>주변</white> <gray>높이 ${around.min()}~${around.max()} (중앙값 ${around.median()}), 거칠기 ${"%.2f".format(around.roughness())} → <aqua>${around.describe()}</aqua>
                    <white>안쪽(현재)</white> <gray>높이 ${inside.min()}~${inside.max()} (중앙값 ${inside.median()})
                    <white>추천</white> <gray>//g ${around.median()}
                    """.trimIndent()
                )
            })
        }
    }
}
