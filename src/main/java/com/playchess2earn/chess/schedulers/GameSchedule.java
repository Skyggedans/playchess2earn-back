package com.playchess2earn.chess.schedulers;

import com.playchess2earn.chess.service.GameService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class GameSchedule {

    @Autowired
    private GameService gameService;

    @Scheduled(cron = "${scheduler.cron.game.timeIsOver:0 * * * * *}")
    public void timeIsOver() {
        gameService.findAllStartedGame()
                .forEach(game -> gameService.timeIsOver(game, System.currentTimeMillis()));
    }

}
