/**
 * Cross-cutting infrastructure: persistence base class, web/STOMP, security,
 * shared events, exceptions, utilities. Marked OPEN so any feature module can
 * reach into its sub-packages (shared.web, shared.security, ...) without
 * having to add a named interface for each.
 */
@org.springframework.modulith.ApplicationModule(
    type = org.springframework.modulith.ApplicationModule.Type.OPEN
)
package com.playchess2earn.chess.shared;
