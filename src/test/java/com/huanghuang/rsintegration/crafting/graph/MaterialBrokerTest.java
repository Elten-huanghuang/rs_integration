package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.graph.MaterialBroker.*;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;

class MaterialBrokerTest extends BootstrapTest {
    private MaterialBroker broker;
    private MaterialKey diamond, iron, gold, copper, stick, potion;
    private MaterialSource initDiamond;

    @BeforeEach void initMaterials() {
        broker = new MaterialBroker();
        diamond = key(Items.DIAMOND); iron = key(Items.IRON_INGOT); gold = key(Items.GOLD_INGOT);
        copper = key(Items.COPPER_INGOT); stick = key(Items.STICK); potion = key(Items.POTION);
        initDiamond = initial(diamond);
    }

    @Test void monitorShortagesConsumeEachAvailableLotOnlyOnceAndDoNotReserveAnything() {
        var source = prod(7);
        broker.publish(source, copper, 4);
        var requests = List.of(req(source, copper, 3), req(source, copper, 3));
        long rev = broker.availabilityRevision();
        assertEquals(reqs(source, copper, 2), broker.monitorShortages(requests, 17));
        assertEquals(4, broker.available(source, copper));
        assertEquals(rev, broker.availabilityRevision());
        broker.publish(source, copper, 2);
        assertTrue(broker.monitorShortages(requests, 17).isEmpty());
        assertNotNull(broker.reserve(nid(10), requests));
    }

    @Test void monitorSeparatesPlannedInitialPoolFromHeldProducerAssetsWithoutMutatingThem() {
        var producer = prod(0);
        broker.publish(initDiamond, diamond, 9_000_000_000L);
        broker.publish(producer, diamond, 50);
        var reserved = res(1, producer, diamond, 20);
        assertMonitor(broker, 50, 9_000_000_000L);
        assertEquals(30, broker.available(producer, diamond));
        broker.commit(reserved);
        assertMonitor(broker, 30, 9_000_000_000L);
        broker.refund(reserved);
        assertMonitor(broker, 50, 9_000_000_000L);
        assertEquals(50, broker.available(producer, diamond));
    }

    @Test void increasedSourceNotificationsAreDeduplicatedAndDoNotChangeMaterialState() {
        MaterialSource source = prod(0, 0), equalSource = prod(0, 0), otherPort = prod(0, 1);
        broker.publish(source, diamond, 2);
        broker.publish(equalSource, diamond, 1);
        broker.publish(otherPort, diamond, 7);
        var requests = reqs(source, diamond, 5);
        long rev = broker.availabilityRevision();
        var sources = drainSources(broker);

        assertEquals(2, sources.size());
        assertEquals(Set.of(source, otherPort), Set.copyOf(sources));
        assertEquals(rev, broker.availabilityRevision());
        assertEquals(10, broker.totalAvailable());
        assertEquals(reqs(source, diamond, 2), broker.shortages(requests));
        assertTrue(drainSources(broker).isEmpty());
        broker.publish(source, diamond, 2);
        assertEquals(List.of(source), drainSources(broker));
        assertTrue(broker.shortages(requests).isEmpty());
    }

    @Test void failedNotificationConsumerLeavesSourcesAvailableForRetry() {
        publishDiamonds(2);
        assertThrows(IllegalStateException.class, () -> broker.drainIncreasedSources(s -> { throw new IllegalStateException("retry"); }));
        assertEquals(List.of(initDiamond), drainSources(broker));
        assertEquals(2, broker.totalAvailable());
    }

    @Test void shortageDetailsStayAccurateAcrossChecksPublicationReservationAndRefund() {
        var requests = reqs(initDiamond, diamond, 5);
        for (int i = 0; i < 3; i++) {
            assertFalse(broker.canReserve(requests));
            assertNull(broker.reserve(nid(0), requests));
            assertEquals(requests, broker.shortages(requests));
        }
        publishDiamonds(3);
        assertFalse(broker.canReserve(requests));
        assertEquals(reqs(initDiamond, diamond, 2), broker.shortages(requests));
        assertEquals(3, broker.available(initDiamond, diamond));

        publishDiamonds(2);
        assertTrue(broker.canReserve(requests));
        assertTrue(broker.shortages(requests).isEmpty());
        assertEquals(5, broker.available(initDiamond, diamond));
        var token = broker.reserve(nid(0), requests);
        assertNotNull(token);
        assertEquals(requests, broker.shortages(requests));
        assertEquals(5, broker.outstanding(initDiamond, diamond));
        broker.commit(token);
        broker.refund(token);
        assertTrue(broker.canReserve(requests));
        assertTrue(broker.shortages(requests).isEmpty());
        assertEquals(5, requests.get(0).quantity());
        assertEquals(5, broker.available(initDiamond, diamond));
    }

    @Test void indexedQueriesKeepFullSourceAndMaterialIdentityAmongUnrelatedLots() {
        MaterialSource source = prod(0, 0), otherPort = prod(0, 1);
        for (int i = 1; i <= 512; i++) broker.publish(prod(i), diamond, 8);
        broker.publish(source, diamond, 2);
        broker.publish(otherPort, diamond, 7);
        publishDiamonds(11);
        var tagged = tagged(Items.DIAMOND, 3, "variant", "tagged");
        var taggedKey = MaterialKey.of(tagged);
        broker.publishActual(source, taggedKey, tagged);
        MaterialSource equalSource = prod(0, 0);
        MaterialKey equalKey = MaterialKey.of(tagged.copy());

        assertEquals(2, broker.available(source, diamond));
        assertEquals(3, broker.available(equalSource, equalKey));
        assertEquals(3, broker.outstanding(equalSource, equalKey));
        var requests = reqs(equalSource, equalKey, 4);
        assertFalse(broker.canReserve(requests));
        assertNull(broker.reserve(nid(600), requests));
        assertEquals(reqs(source, taggedKey, 1), broker.shortages(requests));

        var drained = broker.drainAvailable(equalSource, equalKey, 5);
        assertSingle(drained, 3);
        assertEquals("tagged", drained.get(0).getTag().getString("variant"));
        assertEquals(0, broker.outstanding(source, taggedKey));
        assertEquals(2, broker.available(source, diamond));
        assertEquals(7, broker.available(otherPort, diamond));
        assertEquals(11, broker.available(initDiamond, diamond));
        assertEquals(512L * 8 + 2 + 7 + 11, broker.totalAvailable());
    }

    @Test void indexedLotsKeepRuntimeNbtAndPublicationOrderWhenReturnedAndDrained() {
        MaterialSource source = prod(0), other = prod(1);
        var first = tagged(Items.POTION, 2, "Purity", 1);
        var second = tagged(Items.POTION, 3, "Purity", 2);
        broker.publishActual(source, potion, first);
        broker.publish(other, potion, 9);
        broker.publishActual(source, potion, second);
        var requests = List.of(req(source, potion, 3), req(source, potion, 1));
        assertFalse(broker.canReserve(reqs(source, potion, 6)));
        assertTrue(broker.canReserve(requests));
        var token = broker.reserve(nid(2), requests);
        assertNotNull(token);
        var checkout = broker.checkout(token).producerStacks();
        assertEquals(List.of(2, 2), counts(checkout));
        assertEquals(List.of(1, 2), checkout.stream().map(s -> s.getTag().getInt("Purity")).toList());
        broker.release(token);
        assertEquals(5, broker.available(source, potion));

        token = broker.reserve(nid(2), requests);
        assertNotNull(token);
        broker.commit(token);
        broker.refundCommittedProducerFragments(token, List.of(second.copyWithCount(1)));
        broker.settle(token);
        assertEquals(2, broker.outstanding(source, potion));
        var drained = broker.drainAvailable(source, potion, 5);
        assertSingle(drained, 2);
        assertEquals(2, drained.get(0).getTag().getInt("Purity"));
        assertEquals(9, broker.totalAvailable());
        assertEquals(9, broker.drainAvailableProducerAssets().get(0).getCount());
        assertEquals(0, broker.totalAvailable());
    }

    @Test void consumingAndEmptyTransitionsDoNotAdvanceAvailabilityRevision() {
        publishDiamonds(4);
        drainSources(broker);
        long rev = broker.availabilityRevision();
        commitSettle(res(0, 2));
        broker.takeAvailable(initDiamond, diamond, 1);
        assertEquals(rev, broker.availabilityRevision());

        broker.release(broker.reserve(nid(1), List.of()));
        var committedEmpty = broker.reserve(nid(2), List.of());
        broker.commit(committedEmpty);
        broker.refund(committedEmpty);
        assertEquals(rev, broker.availabilityRevision());
        assertTrue(drainSources(broker).isEmpty());
    }

    @Test void availabilityRevisionTracksEveryReturnPathAndIgnoresUnrelatedRecovery() {
        var source = prod(7);
        assertRevAdvances(() -> broker.publish(source, diamond, 6));
        var token = res(8, source, diamond, 6);
        assertRevAdvances(() -> broker.releaseUnusedReservedFragments(token, List.of(), List.of(new ItemStack(Items.DIAMOND))));
        broker.commit(token);
        assertRevAdvances(() -> broker.refundCommittedProducerFragments(token, List.of(new ItemStack(Items.DIAMOND))));
        long rev = broker.availabilityRevision();
        broker.refundRecoveredProducerFragments(token, List.of(new ItemStack(Items.IRON_INGOT)));
        assertEquals(rev, broker.availabilityRevision());
        assertRevAdvances(() -> broker.refundRecoveredProducerFragments(token, List.of(new ItemStack(Items.DIAMOND))));
        assertRevAdvances(() -> broker.refund(token));
        assertEquals(6, broker.available(source, diamond));
        var next = res(9, source, diamond, 6);
        assertRevAdvances(() -> broker.release(next));
    }

    @Test void partialReturnStillAdvancesRevisionWhenExcessFragmentsAreRejected() {
        publishDiamonds(1);
        var token = res(0, 1);
        assertRevAdvances(() -> assertThrows(IllegalArgumentException.class, () ->
                broker.releaseUnusedReservedFragments(token, List.of(new ItemStack(Items.DIAMOND, 2)), List.of())));
        assertEquals(1, broker.available(initDiamond, diamond));
    }

    @Test void accessFromAnotherThreadFailsBeforeStateCanChange() throws InterruptedException {
        publishDiamonds(1);
        var failure = new AtomicReference<Throwable>();
        var other = new Thread(() -> {
            try { broker.drainAvailableProducerAssets(); } catch (Throwable t) { failure.set(t); }
        }, "material-broker-contract-test");
        other.start();
        other.join();
        assertInstanceOf(IllegalStateException.class, failure.get());
        assertEquals(1, broker.totalAvailable());
    }

    @Test void aggregateQuantitiesSaturateInsteadOfWrapping() {
        publishDiamonds(Integer.MAX_VALUE);
        publishDiamonds(Integer.MAX_VALUE);
        long doubled = (long) Integer.MAX_VALUE * 2L;
        assertEquals(doubled, broker.available(initDiamond, diamond));
        assertEquals(doubled, broker.totalAvailable());
        assertNotNull(res(0, Integer.MAX_VALUE));
        assertNotNull(res(0, Integer.MAX_VALUE));
        assertEquals(0, broker.available(initDiamond, diamond));
        assertEquals(doubled, broker.heldBy(nid(0)));
    }

    @Test void initialRangePreservesOldFifoFragmentsDuringContentionReleaseAndRefund() {
        var source = initial(stick);
        var producer = prod(10);
        MaterialBroker compact = new MaterialBroker(), expanded = new MaterialBroker();
        long width = Integer.MAX_VALUE;
        assertEquals(expanded.publish(source, stick, width), compact.publish(source, stick, width + 1L));
        expanded.publish(source, stick, 1);
        for (var b : List.of(compact, expanded)) {
            assertEquals(2, b.publish(producer, stick, 3));
            assertEquals(3, b.availabilityRevision());
            assertEquals(Set.of(source, producer), Set.copyOf(drainSources(b)));

            var head = b.reserve(nid(0), reqs(source, stick, width - 1));
            var cross = reqs(source, stick, 2);
            var tail = b.reserve(nid(1), cross);
            assertNotNull(head);
            assertNotNull(tail);
            assertEquals(List.of(1, 1), counts(b.checkout(tail).initialStacks()));
            assertFalse(b.canReserve(cross));
            assertNull(b.reserve(nid(2), cross));
            assertEquals(cross, b.monitorShortages(cross, 4));
            assertEquals(width + 1L, b.outstandingInitialMaterials().get(stick));

            b.releaseUnusedReservedFragments(tail, List.of(new ItemStack(Items.STICK)), List.of());
            assertEquals(1, b.heldBy(nid(1)));
            b.commit(tail);
            b.refund(tail);
            assertThrows(IllegalStateException.class, () -> b.refund(tail));
            assertEquals(5, b.availabilityRevision());
            assertEquals(List.of(1, 1), counts(b.drainAvailable(source, stick, 2)));
            b.commit(head);
            b.settle(head);
            assertEquals(0, b.outstanding(source, stick));
            assertEquals(List.of(3), counts(b.drainAvailableProducerAssets()));
        }
    }

    @Test void initialRangeCountsLongQuantitiesWithAtomicShortageChecks() {
        var source = initial(stick);
        long quantity = Long.MAX_VALUE, width = Integer.MAX_VALUE;
        broker.publish(source, stick, quantity);
        assertEquals((quantity - 1) / width + 1L, broker.availabilityRevision());
        assertEquals(quantity, broker.totalAvailable());
        Request first = req(source, stick, quantity), second = req(source, stick, 7);
        assertFalse(broker.canReserve(List.of(first, second)));
        assertNull(broker.reserve(nid(0), List.of(first, second)));
        assertEquals(List.of(second), broker.monitorShortages(List.of(first, second), 1));
        assertTrue(broker.canReserve(List.of(first)));
        var reserve = res(1, source, stick, width + 1);
        assertNotNull(reserve);
        assertEquals(List.of(Integer.MAX_VALUE, 1), counts(broker.checkout(reserve).initialStacks()));
        broker.release(reserve);
        assertEquals(quantity, broker.outstanding(source, stick));
        assertMonitor(broker, 0L, quantity);
    }

    @Test void taggedAndExtendedInitialSharesKeepTemplateAndSourceIdentity() {
        var material = MaterialKey.of(tagged(Items.STICK, 1, "variant", 12));
        var source = initial(material);
        var extension = new MaterialSource.InitialPool(material, id("provider"));
        long quantity = Integer.MAX_VALUE + 1L;
        broker.publish(source, material, quantity);
        broker.publish(extension, material, quantity);
        var reservation = res(1, extension, material, quantity);
        assertNotNull(reservation);
        var fragments = broker.checkout(reservation).fragments();
        assertEquals(List.of(extension, extension), fragments.stream().map(Fragment::source).toList());
        assertEquals(List.of(Integer.MAX_VALUE, 1), fragments.stream().map(f -> f.stack().getCount()).toList());
        assertEquals(List.of(12, 12), fragments.stream().map(f -> f.stack().getTag().getInt("variant")).toList());
        assertEquals(quantity, broker.available(source, material));
    }

    @Test void shortagesOnlyExposeUnmetUnitsAndOutstandingIncludesEveryLiveClaim() {
        publishDiamonds(3);
        var request = reqs(initDiamond, diamond, 5);
        assertNull(broker.reserve(nid(0), request));
        assertEquals(reqs(initDiamond, diamond, 2), broker.shortages(request));

        var token = res(0, 1);
        broker.commit(token);
        assertEquals(3, broker.outstanding(initDiamond, diamond));
        assertEquals(reqs(initDiamond, diamond, 3), broker.shortages(request));
        broker.settle(token);
        assertEquals(2, broker.outstanding(initDiamond, diamond));
        assertEquals(reqs(initDiamond, diamond, 3), broker.shortages(request));
    }

    @Test void competingNodesCannotReserveTheSameUnits() {
        var source = initial(iron);
        broker.publish(source, iron, 1);
        assertNotNull(res(0, source, iron, 1));
        assertNull(res(1, source, iron, 1));
        assertEquals(0, broker.available(source, iron));
    }

    @Test void releaseMakesUndispatchedAssetsAvailableAgain() {
        publishDiamonds(2);
        var token = res(0, 2);
        broker.release(token);
        assertEquals(ReservationState.RELEASED, broker.state(token));
        assertEquals(2, broker.available(initDiamond, diamond));
    }

    @Test void releasedTokensRemainDistinctFromLiveAndNeverIssuedTokensAcrossRetries() {
        publishDiamonds(3);
        var retained = res(0, 1);
        var first = res(1, 2);
        broker.release(first);
        for (int i = 0; i < 1024; i++) {
            var retry = res(1, 2);
            assertNull(res(2, 1));
            broker.release(retry);
        }
        var next = res(2, 2);
        var copy = new ReservationToken(first.value());
        assertEquals(ReservationState.RELEASED, broker.state(copy));
        assertThrows(IllegalStateException.class, () -> broker.checkout(copy));
        assertThrows(IllegalStateException.class, () -> broker.producerFragments(copy));
        assertThrows(IllegalStateException.class, () -> broker.release(copy));
        var unknown = new ReservationToken(next.value() + 1);
        assertNull(broker.state(unknown));
        assertThrows(IllegalArgumentException.class, () -> broker.checkout(unknown));
        assertEquals(ReservationState.RESERVED, broker.state(retained));
        assertEquals(1, broker.heldBy(nid(0)));
        assertEquals(0, broker.heldBy(nid(1)));
        assertEquals(2, broker.heldBy(nid(2)));
        assertEquals(0, broker.totalAvailable());
    }

    @Test void committedAssetsCanSettleButCannotRefundAfterSettlement() {
        publishDiamonds(1);
        var token = res(0, 1);
        commitSettle(token);
        assertEquals(ReservationState.SETTLED, broker.state(token));
        assertThrows(IllegalStateException.class, () -> broker.refund(token));
        assertEquals(0, broker.available(initDiamond, diamond));
    }

    @Test void committedRefundReturnsAssetsExactlyOnce() {
        publishDiamonds(1);
        var token = res(0, 1);
        broker.commit(token);
        broker.refund(token);
        assertEquals(1, broker.available(initDiamond, diamond));
        assertThrows(IllegalStateException.class, () -> broker.refund(token));
        assertEquals(1, broker.available(initDiamond, diamond));
    }

    @Test void unusedReservedFragmentsReturnToTheirOriginalSource() {
        var diamonds = new ItemStack(Items.DIAMOND, 2);
        var producer = prod(7);
        broker.publishActual(initDiamond, diamond, diamonds.copy());
        broker.publishActual(producer, diamond, diamonds.copy());
        var token = broker.reserve(nid(8), List.of(req(initDiamond, diamond, 2), req(producer, diamond, 2)));

        broker.releaseUnusedReservedFragments(token, List.of(diamonds.copy()), List.of());
        assertEquals(2, broker.available(initDiamond, diamond));
        assertEquals(0, broker.available(producer, diamond));
        assertEquals(2, broker.heldBy(nid(8)));
        commitSettle(token);
        assertEquals(0, broker.heldBy(nid(8)));
    }

    @Test void deliveredSurplusExcludesUnitsCommittedByDownstream() {
        publishDiamonds(3);
        var token = res(0, 2);
        broker.commit(token);
        assertEquals(1, broker.takeAvailable(initDiamond, diamond, 3));
        assertEquals(0, broker.available(initDiamond, diamond));
        broker.settle(token);
        assertEquals(0, broker.takeAvailable(initDiamond, diamond, 1));
    }

    @Test void multiRequestReservationIsAtomic() {
        MaterialSource ironSource = initial(iron), goldSource = initial(gold);
        broker.publish(ironSource, iron, 1);
        var requests = List.of(req(ironSource, iron, 1), req(goldSource, gold, 1));
        assertFalse(broker.canReserve(requests));
        assertNull(broker.reserve(nid(0), requests));
        assertEquals(1, broker.available(ironSource, iron));
    }

    @Test void repeatedRequestsForTheSameLotCannotOverPlanIt() {
        publishDiamonds(3);
        var requests = List.of(req(initDiamond, diamond, 2), req(initDiamond, diamond, 2));
        assertFalse(broker.canReserve(requests));
        assertNull(broker.reserve(nid(0), requests));
        assertEquals(3, broker.available(initDiamond, diamond));
    }

    @Test void oneRequestCanConsumeMultipleLotsWithoutLosingUnits() {
        publishDiamonds(2);
        publishDiamonds(3);
        var token = res(0, 4);
        assertNotNull(token);
        assertEquals(1, broker.available(initDiamond, diamond));
        assertEquals(4, broker.heldBy(nid(0)));
        broker.commit(token);
        assertEquals(4, broker.heldBy(nid(0)));
        broker.settle(token);
        assertEquals(0, broker.heldBy(nid(0)));
        assertEquals(1, broker.takeAvailable(initDiamond, diamond, 5));
        assertEquals(0, broker.available(initDiamond, diamond));
    }

    @Test void identicalMaterialCannotCrossInitialAndProducerSources() {
        var producer = prod(7);
        publishDiamonds(1);
        broker.publish(producer, diamond, 2);
        assertNull(res(0, 2));
        assertEquals(1, broker.available(initDiamond, diamond));
        assertEquals(2, broker.available(producer, diamond));

        assertNotNull(broker.reserve(nid(0), List.of(req(initDiamond, diamond, 1), req(producer, diamond, 2))));
        assertEquals(0, broker.available(initDiamond, diamond));
        assertEquals(0, broker.available(producer, diamond));
    }

    @Test void committedProducerOutputIsNeverDeliveredAsSurplus() {
        var producer = prod(7);
        broker.publish(producer, diamond, 3);
        var token = res(0, producer, diamond, 2);
        broker.commit(token);
        assertEquals(1, broker.takeAvailable(producer, diamond, 3));
        assertEquals(0, broker.takeAvailable(producer, diamond, 1));
        broker.settle(token);
        assertEquals(0, broker.takeAvailable(producer, diamond, 1));
    }

    @Test void checkedOutProducerClaimStaysCommittedUntilNodeCompletion() {
        var token = commitProducerDiamonds(2);
        assertEquals(2, broker.checkout(token).producerStacks().get(0).getCount());
        assertEquals(ReservationState.COMMITTED, broker.state(token));
        assertEquals(0, broker.drainAvailableProducerAssets().size());
        broker.settle(token);
        assertEquals(ReservationState.SETTLED, broker.state(token));
    }

    @Test void actualProducerFragmentsAreCheckedOutAndUnavailableForSurplus() {
        var actual = tagged(Items.DIAMOND, 3, "runtime", "preserved");
        var material = MaterialKey.of(actual);
        var source = prod(7);
        broker.publishActual(source, material, actual);

        var token = res(8, source, material, 2);
        assertNotNull(token);
        var checkout = broker.producerFragments(token);
        assertSingle(checkout, 2);
        assertEquals("preserved", checkout.get(0).getTag().getString("runtime"));
        var surplus = broker.drainAvailableProducerAssets();
        assertSingle(surplus, 1);
        assertEquals("preserved", surplus.get(0).getTag().getString("runtime"));

        commitSettle(token);
        assertEquals(0, broker.drainAvailableProducerAssets().size());
    }

    @Test void taglessProducerDeclarationCarriesRuntimeNbtToConsumer() {
        var producer = prod(9);
        broker.publishActual(producer, potion, tagged(Items.POTION, 4, "Purity", 3));
        var token = res(10, producer, potion, 4);
        assertNotNull(token);
        var checkedOut = broker.producerFragments(token).get(0);
        assertEquals(4, checkedOut.getCount());
        assertEquals(3, checkedOut.getTag().getInt("Purity"));
    }

    @Test void checkoutSeparatesExactInitialAndProducerFragments() {
        var initStack = tagged(Items.DIAMOND, 2, "owner", "initial");
        var initKey = MaterialKey.of(initStack);
        var initSrc = initial(initKey);
        broker.publishActual(initSrc, initKey, initStack);

        var prodStack = tagged(Items.DIAMOND, 3, "owner", "producer");
        var prodKey = MaterialKey.of(prodStack);
        var prodSrc = prod(7);
        broker.publishActual(prodSrc, prodKey, prodStack);

        var checkout = broker.checkout(broker.reserve(nid(8), List.of(req(initSrc, initKey, 1), req(prodSrc, prodKey, 2))));
        assertSingle(checkout.initialStacks(), 1);
        assertEquals("initial", checkout.initialStacks().get(0).getTag().getString("owner"));
        assertSingle(checkout.producerStacks(), 2);
        assertEquals("producer", checkout.producerStacks().get(0).getTag().getString("owner"));
    }

    @Test void releasedActualFragmentReturnsToAvailablePoolExactlyOnce() {
        var source = prod(7);
        broker.publishActual(source, diamond, new ItemStack(Items.DIAMOND, 2));
        broker.release(res(8, source, diamond, 2));
        assertSingle(broker.drainAvailableProducerAssets(), 2);
        assertEquals(0, broker.drainAvailableProducerAssets().size());
    }

    @Test void partialCommittedProducerRefundLeavesOnlyDispatchedClaimSettled() {
        var token = commitProducerDiamonds(3);
        broker.refundCommittedProducerFragments(token, List.of(new ItemStack(Items.DIAMOND, 1)));
        broker.settle(token);
        assertSingle(broker.drainAvailableProducerAssets(), 1);
        assertEquals(0, broker.heldBy(nid(8)));
    }

    @Test void recoveredProducerRefundIgnoresUnrelatedInputsAndSettlesMissingQuantity() {
        var token = commitProducerDiamonds(3);
        broker.refundRecoveredProducerFragments(token, List.of(
                new ItemStack(Items.IRON_INGOT, 64), new ItemStack(Items.DIAMOND, 1)));
        broker.settle(token);
        assertSingle(broker.drainAvailableProducerAssets(), 1);
        assertEquals(0, broker.heldBy(nid(8)));
    }

    @Test void illegalTransitionsFailWithoutChangingQuantity() {
        publishDiamonds(2);
        var released = res(0, 1);
        broker.release(released);
        assertThrowsAll(IllegalStateException.class, () -> broker.release(released), () -> broker.commit(released),
                () -> broker.settle(released), () -> broker.refund(released));
        assertEquals(2, broker.available(initDiamond, diamond));

        var committed = res(1, 1);
        broker.commit(committed);
        assertThrowsAll(IllegalStateException.class, () -> broker.commit(committed), () -> broker.release(committed));
        assertEquals(1, broker.available(initDiamond, diamond));
        assertEquals(1, broker.heldBy(nid(1)));
        broker.refund(committed);
        assertEquals(2, broker.available(initDiamond, diamond));
        assertThrowsAll(IllegalStateException.class, () -> broker.refund(committed), () -> broker.settle(committed));
        assertEquals(2, broker.available(initDiamond, diamond));
    }

    @Test void nbtDistinguishesOtherwiseIdenticalMaterials() {
        var red = MaterialKey.of(tagged(Items.DIAMOND, 1, "variant", "red"));
        var blue = MaterialKey.of(tagged(Items.DIAMOND, 1, "variant", "blue"));
        MaterialSource redSrc = initial(red), blueSrc = initial(blue);
        broker.publish(redSrc, red, 1);
        assertNull(res(0, blueSrc, blue, 1));
        assertEquals(1, broker.available(redSrc, red));
        assertEquals(0, broker.available(blueSrc, blue));
    }

    @Test void rejectsInvalidQuantitiesNullsAndUnknownTokens() {
        var unknown = new ReservationToken(99);
        assertThrowsAll(IllegalArgumentException.class,
                () -> broker.publish(initDiamond, diamond, 0), () -> broker.publish(initDiamond, diamond, -1),
                () -> req(initDiamond, diamond, 0), () -> req(initDiamond, diamond, -1),
                () -> broker.takeAvailable(initDiamond, diamond, 0), () -> broker.takeAvailable(initDiamond, diamond, -1),
                () -> broker.commit(unknown), () -> broker.release(unknown),
                () -> broker.settle(unknown), () -> broker.refund(unknown));
        assertThrowsAll(NullPointerException.class, () -> broker.reserve(nid(0), null), () -> broker.reserve(null, List.of()));
        assertNull(broker.state(unknown));
        assertEquals(0, broker.totalAvailable());
    }

    @Test void emptyReservationStillObeysTheStateMachine() {
        var token = broker.reserve(nid(0), List.of());
        assertNotNull(token);
        assertEquals(ReservationState.RESERVED, broker.state(token));
        assertEquals(0, broker.heldBy(nid(0)));
        commitSettle(token);
        assertEquals(ReservationState.SETTLED, broker.state(token));
        assertEquals(0, broker.totalAvailable());
    }

    // ── Local Builders & Fixtures ──

    private static MaterialKey key(Item item) { return MaterialKey.of(new ItemStack(item)); }
    private static MaterialSource initial(MaterialKey k) { return new MaterialSource.InitialPool(k); }
    private static MaterialSource prod(int nodeId) { return prod(nodeId, 0); }
    private static MaterialSource prod(int nodeId, int port) { return new MaterialSource.ProducerOutput(new OutputPortId(nid(nodeId), port)); }
    private static NodeId nid(int id) { return new NodeId(id); }
    private static Request req(MaterialSource s, MaterialKey k, long qty) { return new Request(s, k, qty); }
    private static List<Request> reqs(MaterialSource s, MaterialKey k, long qty) { return List.of(req(s, k, qty)); }
    private static List<Integer> counts(List<ItemStack> stacks) { return stacks.stream().map(ItemStack::getCount).toList(); }
    private static void assertThrowsAll(Class<? extends Throwable> ex, Executable... calls) { for (var c : calls) assertThrows(ex, c); }
    private static void assertSingle(List<ItemStack> stacks, int count) { assertEquals(1, stacks.size()); assertEquals(count, stacks.get(0).getCount()); }
    private void publishDiamonds(int count) { broker.publish(initDiamond, diamond, count); }
    private ReservationToken res(int node, long qty) { return res(node, initDiamond, diamond, qty); }
    @Test void settledAndRefundedTokensKeepTerminalStateAndAccurateTotalAvailable() {
        publishDiamonds(2048);
        var settledTokens = new ArrayList<ReservationToken>();
        var refundedTokens = new ArrayList<ReservationToken>();
        for (int i = 0; i < 512; i++) {
            var s = res(i, 1);
            broker.commit(s);
            broker.settle(s);
            settledTokens.add(s);

            var r = res(i + 1000, 1);
            broker.commit(r);
            broker.refund(r);
            refundedTokens.add(r);
        }
        assertEquals(2048 - 512, broker.totalAvailable());
        for (var s : settledTokens) {
            assertEquals(ReservationState.SETTLED, broker.state(s));
            assertThrows(IllegalStateException.class, () -> broker.settle(s));
            assertThrows(IllegalStateException.class, () -> broker.refund(s));
            assertThrows(IllegalStateException.class, () -> broker.checkout(s));
        }
        for (var r : refundedTokens) {
            assertEquals(ReservationState.REFUNDED, broker.state(r));
            assertThrows(IllegalStateException.class, () -> broker.refund(r));
            assertThrows(IllegalStateException.class, () -> broker.settle(r));
            assertThrows(IllegalStateException.class, () -> broker.release(r));
        }
    }

    private ReservationToken res(int node, MaterialSource s, MaterialKey k, long qty) { return broker.reserve(nid(node), reqs(s, k, qty)); }
    private void commitSettle(ReservationToken t) { broker.commit(t); broker.settle(t); }
    private void assertRevAdvances(Runnable action) { long rev = broker.availabilityRevision(); action.run(); assertTrue(broker.availabilityRevision() > rev); }
    private static ItemStack tagged(Item item, int count, String key, String value) { var s = new ItemStack(item, count); s.getOrCreateTag().putString(key, value); return s; }
    private static ItemStack tagged(Item item, int count, String key, int value) { var s = new ItemStack(item, count); s.getOrCreateTag().putInt(key, value); return s; }

    private ReservationToken commitProducerDiamonds(int count) {
        var source = prod(7);
        broker.publishActual(source, diamond, new ItemStack(Items.DIAMOND, count));
        var token = res(8, source, diamond, count);
        broker.commit(token);
        return token;
    }

    private static List<MaterialSource> drainSources(MaterialBroker broker) {
        var sources = new ArrayList<MaterialSource>();
        broker.drainIncreasedSources(sources::add);
        return sources;
    }

    private static void assertMonitor(MaterialBroker broker, long held, long toExtract) {
        long rev = broker.availabilityRevision();
        var view = new CraftMaterialView.Builder();
        broker.visitMonitorMaterials((k, available, planned) -> view.add(k, available, 0, 0, 0, planned, 0, false));
        assertEquals(1, view.build().rows().size());
        assertEquals(held, view.build().rows().get(0).available());
        assertEquals(toExtract, view.build().rows().get(0).toExtract());
        assertEquals(rev, broker.availabilityRevision());
    }
}
