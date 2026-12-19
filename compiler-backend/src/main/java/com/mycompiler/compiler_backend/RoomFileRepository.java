package com.mycompiler.compiler_backend;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RoomFileRepository extends JpaRepository<RoomFileEntity, Long> {

    List<RoomFileEntity> findByRoomIdOrderByIdAsc(String roomId);

    Optional<RoomFileEntity> findByRoomIdAndName(String roomId, String name);

    void deleteByRoomId(String roomId);

    void deleteByRoomIdAndName(String roomId, String name);
}