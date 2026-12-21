package com.mycompiler.compiler_backend;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RoomMemberRepository extends JpaRepository<RoomMemberEntity, Long> {

    Optional<RoomMemberEntity> findByRoomIdAndUserEmail(String roomId, String userEmail);

    List<RoomMemberEntity> findByUserEmail(String userEmail);

    void deleteByRoomId(String roomId);

    void deleteByRoomIdAndUserEmail(String roomId, String userEmail);
}