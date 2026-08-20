package com.playchess2earn.chess.geo

import org.springframework.data.jpa.repository.JpaRepository


interface GeoWaitlistRepository : JpaRepository<GeoWaitlistEntry, Long>
