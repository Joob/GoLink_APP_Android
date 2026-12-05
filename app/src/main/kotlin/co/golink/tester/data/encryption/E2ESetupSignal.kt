package co.golink.tester.data.encryption

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * O servidor recusou um pedido porque a conta ainda não tem chaves E2E
 * (409 `e2e_setup_required` — o E2E é obrigatório). Sem dependências de
 * propósito: o interceptor HTTP escreve aqui e o gate lê, sem ciclo entre a rede
 * e o [E2EKeyManager].
 */
@Singleton
class E2ESetupSignal @Inject constructor() {
    private val _ticks = MutableStateFlow(0)
    /** Sobe a cada recusa do servidor. */
    val ticks: StateFlow<Int> = _ticks.asStateFlow()

    fun raise() { _ticks.value = _ticks.value + 1 }
}
