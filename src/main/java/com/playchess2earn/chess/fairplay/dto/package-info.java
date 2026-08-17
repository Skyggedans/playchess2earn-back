/**
 * The fair-play dossier types the tribunal renders for a review panel.
 *
 * <p>Declared a named interface because module sub-packages are internal by
 * default and {@code tribunal} has to read these. Nothing else in {@code
 * fairplay} is exposed: the scoring, the thresholds and the raw reports stay
 * inside the module.
 */
@org.springframework.modulith.NamedInterface("dto")
package com.playchess2earn.chess.fairplay.dto;
