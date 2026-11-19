package com.innocodes.payflow.payment.repository;

import com.innocodes.payflow.payment.entity.OutboxEvent;
import com.innocodes.payflow.payment.enums.OutboxEventStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    @org.springframework.data.jpa.repository.Query(value = "SELECT * FROM outbox_events WHERE status='PENDING' ORDER BY created_at LIMIT 20 FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<OutboxEvent> claimPending();

    List<OutboxEvent> findTop100ByStatusOrderByCreatedAtAsc(
            OutboxEventStatus status
    );
}