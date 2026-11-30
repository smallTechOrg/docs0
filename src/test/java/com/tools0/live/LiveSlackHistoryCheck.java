package com.tools0.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.tools0.IntegrationTest;
import com.tools0.config.Tools0Properties;
import com.tools0.knowledge.DocumentStore;
import com.tools0.slack.BoltSlackMessenger;
import com.tools0.slack.IdentityService;
import com.tools0.slack.SlackMessenger.ChannelInfo;
import com.tools0.source.SourceRepository;
import com.tools0.source.SyncCounts;
import com.tools0.source.SyncRunRepository;
import com.tools0.source.slack.SlackChannel;
import com.tools0.source.slack.SlackHistoryConnection;
import com.tools0.source.slack.SlackHistoryConnector;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Real-credential, read-only check of the Slack history connector: lists the channels the bot can see,
 * then syncs the last day of one channel into the test database and prints counts only. It never posts
 * anything and never prints a channel name, a message, an email or a token.
 *
 * <p>Skipped unless TOOLS0_LIVE=1. Needs TOOLS0_SLACK_BOT_TOKEN in the environment; set
 * TOOLS0_LIVE_SLACK_CHANNEL to a channel id to pick the channel, otherwise the first public channel the
 * bot is already in is used. Run by hand, never as part of the gate.
 */
@EnabledIfEnvironmentVariable(named = "TOOLS0_LIVE", matches = "1")
@EnabledIfEnvironmentVariable(named = "TOOLS0_SLACK_BOT_TOKEN", matches = ".+")
class LiveSlackHistoryCheck extends IntegrationTest {

    @Autowired
    SourceRepository sources;

    @Autowired
    DocumentStore store;

    @Autowired
    SyncRunRepository runs;

    @Test
    void listsChannelsAndRendersTheLastDayOfOne() throws Exception {
        Tools0Properties props = new Tools0Properties(null, null, null,
                new Tools0Properties.Slack(System.getenv("TOOLS0_SLACK_BOT_TOKEN"), ""), null, null, null, null, null);
        BoltSlackMessenger messenger = new BoltSlackMessenger(System.getenv("TOOLS0_SLACK_BOT_TOKEN"));

        List<ChannelInfo> channels = messenger.listChannels();
        long publicCount = channels.stream().filter(c -> !c.isPrivate()).count();
        long privateCount = channels.stream().filter(ChannelInfo::isPrivate).count();
        long joined = channels.stream().filter(ChannelInfo::member).count();
        System.out.println("SLACK channels=" + channels.size() + " public=" + publicCount + " private=" + privateCount
                + " botIsIn=" + joined + " scopes=" + messenger.botScopes().size());
        assertThat(channels).isNotEmpty();

        String wanted = System.getenv("TOOLS0_LIVE_SLACK_CHANNEL");
        ChannelInfo pick = channels.stream()
                .filter(c -> wanted != null && !wanted.isBlank() ? c.id().equals(wanted) : !c.isPrivate() && c.member())
                .findFirst().orElseThrow(() -> new AssertionError("no suitable channel; set TOOLS0_LIVE_SLACK_CHANNEL"));

        IdentityService identities = new IdentityService(jdbc, t -> messenger);
        SlackHistoryConnection connection = new SlackHistoryConnection(sources);
        connection.setChannels(tenant.id(), List.of(new SlackChannel(pick.id(), pick.name(), pick.isPrivate())));
        SlackHistoryConnector connector = new SlackHistoryConnector(t -> messenger, identities, connection, store, runs, 1);

        SyncCounts counts = connector.sync(tenant.id(), connection.source(tenant.id()).orElseThrow().id());
        long documents = store.count(tenant.id(), connection.source(tenant.id()).orElseThrow().id());
        long restricted = jdbc.sql("SELECT count(*) FROM document WHERE restricted").query(Long.class).single();
        System.out.println("SLACK sync private=" + pick.isPrivate() + " counts=" + counts + " documents=" + documents
                + " restricted=" + restricted + " emailScopeMissing=" + identities.emailScopeMissing(tenant.id()));
        assertThat(counts.failed()).isZero();
    }
}
