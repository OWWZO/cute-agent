package org.wwz.ai.domain.agent.ledger;

/**
 * 当前进程的启动标识。看门狗据此区分「本进程漏结算」与「进程重启留下的孤儿」。
 */
public interface BootIdProvider {

    String currentBootId();
}
