package com.mycompiler.compiler_backend;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RoomRepository extends JpaRepository<RoomEntity, String> {

    List<RoomEntity> findByOwnerEmailOrderByUpdatedAtDesc(String ownerEmail);

    long countByOwnerEmail(String ownerEmail);
}