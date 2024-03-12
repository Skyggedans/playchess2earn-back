package com.playchess2earn.chess.schedulers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import com.playchess2earn.chess.service.GameService;

@Component
public class GameSchedule {

    private final String CACHE_GAME_TIMERS = "timers_cache";

    @Autowired
    private GameService gameService;

    @Autowired
    @Qualifier("asyncTaskExecutor")
    private ThreadPoolTaskExecutor executorService;

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    // @Async("asyncTaskExecutor")
    @Scheduled(fixedRate = 200)
    public void gameTimersChecker() {
        redisTemplate
                .keys(CACHE_GAME_TIMERS + "*")
                .parallelStream()
                .forEach(key -> {
                    executorService.submit(() -> {
                        final String gameId = key.split("::", 2)[1];

                        gameService.checkGameTimers(gameId);
                    });
                });
    }

}
