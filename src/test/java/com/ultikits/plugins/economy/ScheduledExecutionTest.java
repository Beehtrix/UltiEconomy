package com.ultikits.plugins.economy;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.plugins.economy.service.*;
import com.ultikits.plugins.economy.service.LeaderboardService.LeaderboardEntry;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.annotations.Scheduled;
import com.ultikits.ultitools.context.SimpleContainer;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.scheduling.Scheduler;
import com.ultikits.ultitools.scheduling.TaskContext;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import com.ultikits.ultitools.testkit.config.ConfigOverride;
import com.ultikits.ultitools.testkit.time.TestTime;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.MessageKey;
import com.ultikits.ultitools.text.Messages;
import fixture.economy.vault.VaultPresenceFixture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockbukkit.mockbukkit.ServerMock;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = {
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.enabled", value = "true"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.interval", value = "1")
})
class ScheduledExecutionTest {
    @Autowired private UltiEconomy module;
    @Autowired private EconomyService economy;
    @Autowired private InterestService interest;

    private record Event(String name, Thread thread) {
        Event(String name) {
            this(name, Thread.currentThread());
        }
    }

    @Test
    void twoPeriodsWriteOffThreadBeforeServerMessages(ServerMock server) throws Exception {
        var player = server.addPlayer();
        var id = player.getUniqueId();
        assertThat(economy.setBank(id, 10000)).isTrue();
        var main = Thread.currentThread();
        var events = new CopyOnWriteArrayList<Event>();
        var storage = module.getDataOperator(PlayerAccountEntity.class);
        DataOperator<PlayerAccountEntity> observed = mock(DataOperator.class);
        when(observed.getAll()).thenAnswer(call -> {
            events.add(new Event("scan"));
            return storage.getAll();
        });
        when(observed.updateIf(any(), any(WhereCondition[].class))).thenAnswer(call -> {
            boolean written = storage.updateIf(call.getArgument(0),
                    (WhereCondition[]) call.getRawArguments()[1]);
            events.add(new Event("write " + written));
            return written;
        });
        var messages = module.getContext().getBean(Messages.class);
        var output = mock(Messages.class, org.mockito.AdditionalAnswers.delegatesTo(messages));
        doAnswer(call -> {
            events.add(new Event("send " + economy.getBank(id)));
            messages.send(player, (MessageKey) call.getArgument(1), (Arg[]) call.getRawArguments()[2]);
            return null;
        }).when(output).send(eq(player), any(MessageKey.class), any(Arg[].class));

        // Observe the registered instance so both payments come from the real timer.
        var operatorField = InterestService.class.getDeclaredField("dataOperator");
        var messagesField = InterestService.class.getDeclaredField("messages");
        operatorField.setAccessible(true);
        messagesField.setAccessible(true);
        var originalOperator = operatorField.get(interest);
        var originalMessages = messagesField.get(interest);
        try {
            operatorField.set(interest, observed);
            messagesField.set(interest, output);
            var schedule = InterestService.class.getMethod("payInterestIfEnabled").getAnnotation(Scheduled.class);
            var time = new TestTime(server);
            for (int period = 0; period < 2; period++) {
                time.advanceTicksFor(period == 0 ? 19 : 17, schedule);
                assertThat(events).hasSize(period * 3);
                time.advanceTicksFor(1, schedule);
                int writes = period * 3 + 2;
                WorkerTicks.finish(server, () -> events.size() >= writes);
                assertThat(events).hasSize(writes + 1);
            }
        } finally {
            operatorField.set(interest, originalOperator);
            messagesField.set(interest, originalMessages);
        }
        assertThat(events).extracting(Event::name).containsExactly(
                "scan", "write true", "send 10300.0", "scan", "write true", "send 10609.0");
        for (int i : List.of(0, 3)) {
            assertThat(events.get(i).thread()).isNotSameAs(main);
            assertThat(events.get(i + 1).thread()).isSameAs(events.get(i).thread());
            assertThat(events.get(i + 2).thread()).isSameAs(main);
        }
    }

    @Test
    void scheduledWorkerScansAndSortsBothBoards() throws Exception {
        var plugin = mock(UltiEconomy.class);
        var scheduler = mock(Scheduler.class);
        var worker = mock(TaskContext.class);
        when(plugin.getContext()).thenReturn(mock(SimpleContainer.class));
        when(plugin.getContext().getBean(Scheduler.class)).thenReturn(scheduler);
        when(scheduler.async()).thenReturn(worker);
        var currencies = mock(CurrencyManager.class);
        when(plugin.getCurrencyManager()).thenReturn(currencies);
        when(currencies.getPrimaryCurrencyId()).thenReturn("coins");
        when(currencies.getAllCurrencies()).thenReturn(List.of(CurrencyDefinition.builder().id("gems").build()));
        DataOperator<PlayerAccountEntity> accounts = mock(DataOperator.class);
        DataOperator<CurrencyBalanceEntity> balances = mock(DataOperator.class);
        when(plugin.getDataOperator(PlayerAccountEntity.class)).thenReturn(accounts);
        when(plugin.getDataOperator(CurrencyBalanceEntity.class)).thenReturn(balances);
        var board = new LeaderboardService(plugin);
        when(accounts.getAll()).thenReturn(List.of(new PlayerAccountEntity("a", "A", 1, 0)));
        when(balances.getAll()).thenReturn(List.of(new CurrencyBalanceEntity("a", "gems", 3, 0)));
        board.refreshAll();
        var previous = board.getTopPlayers(1);
        var gems = board.getTopPlayers(1, "gems");
        assertThat(previous).hasSize(1);
        assertThat(gems).hasSize(1);
        var sortingGems = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var scans = new CopyOnWriteArrayList<Thread>();
        when(accounts.getAll()).thenAnswer(call -> {
            scans.add(Thread.currentThread());
            return List.of(new PlayerAccountEntity("a", "A", 1, 0), new PlayerAccountEntity("b", "B", 2, 0));
        });
        when(balances.getAll()).thenAnswer(call -> {
            scans.add(Thread.currentThread());
            return List.of(new CurrencyBalanceEntity("a", "gems", 3, 0), new CurrencyBalanceEntity("b", "gems", 4, 0));
        });
        var trigger = Arrays.stream(LeaderboardService.class.getMethods())
                .filter(method -> method.isAnnotationPresent(Scheduled.class)).findFirst().orElseThrow();
        trigger.invoke(board);
        assertThat(scans).isEmpty();
        var job = ArgumentCaptor.forClass(Runnable.class);
        verify(worker).execute(job.capture());
        var comparisons = new CopyOnWriteArrayList<Double>();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var refresh = executor.submit(() -> {
                var thread = Thread.currentThread();
                // The comparator reads each entry's wealth during sorting, after row mapping.
                try (var entries = mockConstruction(LeaderboardEntry.class, (entry, context) -> {
                    double wealth = (double) context.arguments().get(2);
                    when(entry.getTotalWealth()).thenAnswer(call -> {
                        assertThat(Thread.currentThread()).isSameAs(thread);
                        if (wealth >= 3) {
                            sortingGems.countDown();
                            assertThat(resume.await(5, TimeUnit.SECONDS)).isTrue();
                        }
                        comparisons.add(wealth);
                        return wealth;
                    });
                })) {
                    job.getValue().run();
                    assertThat(entries.constructed()).hasSize(4);
                    var made = entries.constructed();
                    assertThat(board.getTopPlayers(2)).containsExactly(made.get(1), made.get(0));
                    assertThat(board.getTopPlayers(2, "gems")).containsExactly(made.get(3), made.get(2));
                    assertThat(scans).containsExactly(thread, thread);
                }
            });
            try {
                assertThat(sortingGems.await(5, TimeUnit.SECONDS)).isTrue();
                trigger.invoke(board);
                verify(worker, times(1)).execute(any(Runnable.class));
                assertThat(board.getTopPlayers(1)).isEqualTo(previous);
                assertThat(board.getTopPlayers(1, "gems")).isEqualTo(gems);
            } finally {
                resume.countDown();
            }
            refresh.get(10, TimeUnit.SECONDS);
        }
        assertThat(comparisons).contains(1d, 2d, 3d, 4d);
    }
}
