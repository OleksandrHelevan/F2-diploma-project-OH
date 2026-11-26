package com.bricklayers.siteservice.service;

import com.bricklayers.common.events.SiteEvent;
import com.bricklayers.common.events.SiteEventType;
import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserDirectoryUnavailableException;
import com.bricklayers.siteservice.client.UserLookup;
import com.bricklayers.siteservice.client.UserNotFoundException;
import com.bricklayers.siteservice.domain.ConstructionSite;
import com.bricklayers.siteservice.domain.SiteRepository;
import com.bricklayers.siteservice.domain.SiteStatus;
import com.bricklayers.siteservice.dto.CreateSiteRequest;
import com.bricklayers.siteservice.events.SiteEventRecorder;
import com.bricklayers.siteservice.sharding.ShardExecutor;
import com.bricklayers.siteservice.sharding.ShardRegistry;
import com.bricklayers.siteservice.sharding.ShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SiteServiceTest {
    private final SiteRepository sites = mock(SiteRepository.class);
    private final SiteEventRecorder events = mock(SiteEventRecorder.class);
    private final UserLookup users = mock(UserLookup.class);
    private final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    private SiteService service;

    private final UUID companyId = UUID.randomUUID();
    private final RemoteUser ivan = foreman("Ivan", "Petrenko", "ivan@example.com");
    private final RemoteUser petro = foreman("Petro", "Sydorenko", "petro@example.com");

    @BeforeEach
    void setUp() {
        when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(sites.save(any(ConstructionSite.class))).thenAnswer(call -> call.getArgument(0));
        service = new SiteService(sites, events, users, tx,
                new ShardRouter(ShardRouter.Key.COMPANY, ShardRouter.Mapping.CONSISTENT, 1),
                new ShardExecutor(new ShardRegistry(List.of("shard-a"), List.of(mock(DataSource.class)))));
    }

    @Test
    void register_savesThePlannedSiteAndRecordsExactlyOneEvent() {
        when(users.find(ivan.id(), "token")).thenReturn(ivan);

        ConstructionSite site = service.register(new CreateSiteRequest(" Block A ", "Kyiv, Khreshchatyk 1", ivan.id()), "token");

        assertThat(site.getName()).isEqualTo("Block A");
        assertThat(site.getStatus()).isEqualTo(SiteStatus.PLANNED);
        assertThat(site.getForemanEmail()).isEqualTo("ivan@example.com");
        assertThat(site.getCompanyId()).isEqualTo(companyId);
        SiteEvent event = recordedEvent();
        assertThat(event.type()).isEqualTo(SiteEventType.SITE_REGISTERED);
        assertThat(event.siteId()).isEqualTo(site.getId());
        assertThat(event.foremanEmail()).isEqualTo("ivan@example.com");
        assertThat(event.foremanName()).isEqualTo("Ivan Petrenko");
        assertThat(event.status()).isEqualTo("PLANNED");
        assertThat(event.eventId()).isNotNull();
    }

    @Test
    void register_withUnknownForeman_changesNothingAndPublishesNothing() {
        when(users.find(ivan.id(), "token")).thenThrow(new UserNotFoundException(ivan.id()));

        assertThatThrownBy(() -> service.register(new CreateSiteRequest("A", "B", ivan.id()), "token"))
                .isInstanceOf(UserNotFoundException.class);

        verifyNoInteractions(sites, events);
    }

    @Test
    void register_whenUserServiceIsDown_changesNothingAndPublishesNothing() {
        when(users.find(ivan.id(), "token")).thenThrow(new UserDirectoryUnavailableException("test", new RuntimeException("down")));

        assertThatThrownBy(() -> service.register(new CreateSiteRequest("A", "B", ivan.id()), "token"))
                .isInstanceOf(UserDirectoryUnavailableException.class);

        verifyNoInteractions(sites, events);
    }

    @Test
    void register_rejectsUsersThatAreNotActiveForemen() {
        RemoteUser builder = new RemoteUser(UUID.randomUUID(), "bob", "bob@example.com", "Bob", null, "BUILDER", companyId, true);
        RemoteUser inactive = new RemoteUser(UUID.randomUUID(), "old", "old@example.com", "Old", null, "FOREMAN", companyId, false);
        when(users.find(builder.id(), "t")).thenReturn(builder);
        when(users.find(inactive.id(), "t")).thenReturn(inactive);

        assertThatThrownBy(() -> service.register(new CreateSiteRequest("A", "B", builder.id()), "t"))
                .isInstanceOf(ForemanRejectedException.class).hasMessageContaining("BUILDER");
        assertThatThrownBy(() -> service.register(new CreateSiteRequest("A", "B", inactive.id()), "t"))
                .isInstanceOf(ForemanRejectedException.class).hasMessageContaining("not active");

        verifyNoInteractions(sites, events);
    }

    @Test
    void changeStatus_followsTheLifecycleAndRecordsTheTransition() {
        ConstructionSite site = site(SiteStatus.PLANNED);
        when(sites.findById(site.getId())).thenReturn(Optional.of(site));

        service.changeStatus(site.getId(), SiteStatus.IN_PROGRESS);

        assertThat(site.getStatus()).isEqualTo(SiteStatus.IN_PROGRESS);
        SiteEvent event = recordedEvent();
        assertThat(event.type()).isEqualTo(SiteEventType.SITE_STATUS_CHANGED);
        assertThat(event.previousStatus()).isEqualTo("PLANNED");
        assertThat(event.status()).isEqualTo("IN_PROGRESS");
    }

    @Test
    void changeStatus_rejectsIllegalTransitionsWithoutAnEvent() {
        ConstructionSite site = site(SiteStatus.PLANNED);
        when(sites.findById(site.getId())).thenReturn(Optional.of(site));

        assertThatThrownBy(() -> service.changeStatus(site.getId(), SiteStatus.COMPLETED))
                .isInstanceOf(InvalidStatusTransitionException.class);

        assertThat(site.getStatus()).isEqualTo(SiteStatus.PLANNED);
        verify(events, never()).record(any());
    }

    @Test
    void changeStatus_ofMissingSiteIsNotFound() {
        UUID id = UUID.randomUUID();
        when(sites.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.changeStatus(id, SiteStatus.IN_PROGRESS)).isInstanceOf(SiteNotFoundException.class);
        verify(events, never()).record(any());
    }

    @Test
    void reassignForeman_notifiesTheNewForemanAndNamesThePreviousOne() {
        ConstructionSite site = site(SiteStatus.IN_PROGRESS);
        when(sites.findById(site.getId())).thenReturn(Optional.of(site));
        when(users.find(petro.id(), "token")).thenReturn(petro);

        service.reassignForeman(site.getId(), petro.id(), "token");

        assertThat(site.getForemanId()).isEqualTo(petro.id());
        SiteEvent event = recordedEvent();
        assertThat(event.type()).isEqualTo(SiteEventType.FOREMAN_REASSIGNED);
        assertThat(event.foremanEmail()).isEqualTo("petro@example.com");
        assertThat(event.previousForemanName()).isEqualTo("Ivan Petrenko");
    }

    @Test
    void reassignForeman_ofCompletedSiteIsRejected() {
        ConstructionSite site = site(SiteStatus.COMPLETED);
        when(sites.findById(site.getId())).thenReturn(Optional.of(site));
        when(users.find(petro.id(), "token")).thenReturn(petro);

        assertThatThrownBy(() -> service.reassignForeman(site.getId(), petro.id(), "token"))
                .isInstanceOf(InvalidStatusTransitionException.class);
        verify(events, never()).record(any());
    }

    @Test
    void failureWhileRecordingTheEventPropagatesSoTheTransactionRollsBack() {
        when(users.find(ivan.id(), "token")).thenReturn(ivan);
        doThrow(new IllegalStateException("outbox insert failed")).when(events).record(any());

        assertThatThrownBy(() -> service.register(new CreateSiteRequest("A", "B", ivan.id()), "token"))
                .isInstanceOf(IllegalStateException.class);

        verify(tx).rollback(any());
        verify(tx, never()).commit(any());
    }

    private SiteEvent recordedEvent() {
        ArgumentCaptor<SiteEvent> captor = ArgumentCaptor.forClass(SiteEvent.class);
        verify(events).record(captor.capture());
        return captor.getValue();
    }

    private RemoteUser foreman(String first, String last, String email) {
        return new RemoteUser(UUID.randomUUID(), first.toLowerCase(), email, first, last, "FOREMAN", companyId, true);
    }

    private ConstructionSite site(SiteStatus status) {
        return ConstructionSite.builder().id(UUID.randomUUID()).name("Block A").address("Kyiv").status(status)
                .companyId(companyId).foremanId(ivan.id()).foremanName("Ivan Petrenko").foremanEmail("ivan@example.com")
                .build();
    }
}
