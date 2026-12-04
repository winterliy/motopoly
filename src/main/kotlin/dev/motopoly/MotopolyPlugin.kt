package dev.motopoly

import dev.motopoly.command.MotopolyCommands
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.Executor

private val miniMessage = MiniMessage.miniMessage()

fun CommandSender.msg(text: String) = sendMessage(miniMessage.deserialize("<dark_aqua>[Motopoly]</dark_aqua> $text"))

class MotopolyPlugin : JavaPlugin() {
    lateinit var settings: Settings
        private set
    val async = Executor { Bukkit.getScheduler().runTaskAsynchronously(this, it) }

    override fun onEnable() {
        saveDefaultConfig()
        loadSettings()
        val commands = MotopolyCommands(this)
        commands.register()
        server.pluginManager.registerEvents(commands, this)
    }

    fun loadSettings() {
        reloadConfig()
        settings = Settings.load(config)
    }
}
