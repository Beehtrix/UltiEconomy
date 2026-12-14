package com.ultikits.plugins.economy;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.service.InterestService;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.annotations.Scheduled;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import com.ultikits.ultitools.testkit.config.ConfigOverride;
import com.ultikits.ultitools.testkit.text.MessageAssertions;
import com.ultikits.ultitools.testkit.time.TestTime;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import fixture.economy.vault.VaultPresenceFixture;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.ServerMock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = {
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.enabled", value = "true"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.interval", value = "1"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.rate", value = "0.03"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "bank.max-balance", value = "-1")
})
@org.junit.jupiter.api.TestMethodOrder(org.junit.jupiter.api.MethodOrderer.OrderAnnotation.class)
class EconomyScheduleIntegrationTest {
    @Autowired
    private EconomyService economy;

    @Autowired
    private UltiEconomy module;

    @Test
    @org.junit.jupiter.api.Order(1)
    void interestStartsOnItsDueTickAndNotifiesAfterCommit(ServerMock server) throws NoSuchMethodException {
        var player = server.addPlayer();
        var uuid = player.getUniqueId();
        economy.getOrCreateAccount(uuid, player.getName());
        assertThat(economy.setCash(uuid, 1000)).isTrue();
        assertThat(economy.setBank(uuid, 1000)).isTrue();
        while (player.nextComponentMessage() != null) {
        }

        var schedule = InterestService.class.getMethod("payInterestIfEnabled").getAnnotation(Scheduled.class);
        var time = new TestTime(server);
        time.advanceTicksFor(19, schedule);
        assertThat(economy.getBank(uuid)).isEqualTo(1000);
        assertThat(player.nextComponentMessage()).isNull();

        time.advanceTicksFor(1, schedule);
        WorkerTicks.finish(server, () -> economy.getBank(uuid) == 1030);
        assertThat(economy.getBank(uuid)).isEqualTo(1030);
        var messages = module.getContext().getBean(Messages.class);
        new MessageAssertions(messages).assertMessage(player, messages.key("economy.interest.received"),
                Arg.string("amount", economy.formatAmount(30)));
        assertThat(economy.depositToBank(uuid, 1000)).isTrue();
        assertThat(economy.getBank(uuid)).isEqualTo(2030);
        assertThat(economy.getCash(uuid)).isZero();
    }

    @Test
    void interestCreditsFractionalCentsWithoutRounding(ServerMock server) throws NoSuchMethodException {
        var player = server.addPlayer();
        var uuid = player.getUniqueId();
        economy.getOrCreateAccount(uuid, player.getName());
        assertThat(economy.setBank(uuid, 1234.56)).isTrue();

        var schedule = InterestService.class.getMethod("payInterestIfEnabled").getAnnotation(Scheduled.class);
        new TestTime(server).advanceTicksFor(20, schedule);
        WorkerTicks.finish(server, () -> economy.getBank(uuid) > 1234.56);

        assertThat(economy.getBank(uuid)).isCloseTo(1271.5968, within(1e-9));
    }
}
