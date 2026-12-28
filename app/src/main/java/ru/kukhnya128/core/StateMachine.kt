package ru.kukhnya128.core

/** Семь состояний кольца и чистые переходы. Истёкший ключ туннель не поднимает. */
object StateMachine {

    const val HANDSHAKE_TIMEOUT_MS = 8_000L

    enum class Phase { EMPTY, IDLE, HANDSHAKE, ONLINE, PORT_BLOCKED, KEY_EXPIRED, NO_NET }

    data class State(
        val phase: Phase = Phase.EMPTY,
        val port: Int? = null,
        val refused: List<Int> = emptyList(),
        val reason: String? = null,
    ) {
        val isConnected: Boolean get() = phase == Phase.ONLINE
        val isBusy: Boolean get() = phase == Phase.HANDSHAKE

        val ringText: String
            get() = when (phase) {
                Phase.EMPTY, Phase.IDLE -> "ПОДКЛЮЧИТЬ"
                Phase.HANDSHAKE -> "РУКОПОЖАТИЕ…"
                Phase.ONLINE -> "ОТКЛЮЧИТЬ"
                Phase.PORT_BLOCKED -> "ПОРТ РЕЖЕТ\nПРОБУЮ " + (port ?: 8443)
                Phase.KEY_EXPIRED -> "КЛЮЧ ИСТЁК\nНАПИШИ БОТУ"
                Phase.NO_NET -> "НЕТ СЕТИ"
            }
    }

    sealed class Event {
        data object Connect : Event()
        data object Disconnect : Event()
        data object HandshakeOk : Event()
        data object HandshakeTimeout : Event()
        data class PortRefused(val port: Int) : Event()
        data object NetworkLost : Event()
        data object NetworkBack : Event()
        data object ExpiryCheck : Event()
        data object ProfileRemoved : Event()
    }

    fun reduce(
        state: State,
        event: Event,
        profile: KeyParser.Profile?,
        hasNetwork: Boolean = true,
        nowSec: Long = System.currentTimeMillis() / 1000,
    ): State {
        val expired = profile?.isExpired(nowSec) == true

        when (event) {
            Event.Connect, Event.ExpiryCheck, Event.HandshakeOk -> when {
                profile == null -> return State(Phase.EMPTY)
                expired -> return State(Phase.KEY_EXPIRED, reason = "Срок доступа закончился")
            }
            else -> Unit
        }

        return when (event) {
            Event.Connect -> when {
                !hasNetwork -> State(Phase.NO_NET, reason = "Нет сети")
                state.phase == Phase.HANDSHAKE || state.phase == Phase.ONLINE -> state
                else -> State(
                    Phase.HANDSHAKE,
                    port = profile?.ports?.firstOrNull() ?: 8443,
                    refused = emptyList(),
                )
            }

            Event.Disconnect -> if (profile == null) State(Phase.EMPTY)
                else if (expired) State(Phase.KEY_EXPIRED)
                else State(Phase.IDLE)

            Event.HandshakeOk -> if (state.phase == Phase.HANDSHAKE)
                State(Phase.ONLINE, port = state.port) else state

            Event.HandshakeTimeout -> nextPort(state, profile)

            is Event.PortRefused -> nextPort(
                state.copy(refused = (state.refused + event.port).distinct()), profile,
            )

            Event.NetworkLost -> if (state.phase == Phase.ONLINE || state.phase == Phase.HANDSHAKE)
                State(Phase.NO_NET, reason = "Сеть пропала") else state

            Event.NetworkBack -> if (state.phase == Phase.NO_NET)
                if (expired) State(Phase.KEY_EXPIRED) else State(Phase.IDLE) else state

            Event.ExpiryCheck -> if (expired) State(Phase.KEY_EXPIRED) else state

            Event.ProfileRemoved -> State(Phase.EMPTY)
        }
    }

    private fun nextPort(state: State, profile: KeyParser.Profile?): State {
        val all = profile?.ports ?: listOf(8443)
        val next = all.firstOrNull { it !in state.refused }
        return if (next == null)
            State(Phase.PORT_BLOCKED, refused = state.refused,
                reason = "Порты ${all.joinToString()} закрыты")
        else State(Phase.HANDSHAKE, port = next, refused = state.refused)
    }
}
