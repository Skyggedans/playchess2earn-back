/**
 * The reputation module's wire types. A named interface for the same reason
 * {@code game.dto} is one: these already travel to the client over HTTP, and a
 * module that composes them (the profile activity feed) should read the DTO
 * rather than reach past the query service for the entity.
 */
@org.springframework.modulith.NamedInterface("dto")
package com.playchess2earn.chess.reputation.dto;
