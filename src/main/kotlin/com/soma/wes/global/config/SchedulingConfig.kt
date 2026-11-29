package com.soma.wes.global.config

import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

/** `@Scheduled`를 켠다. */
@Configuration
@EnableScheduling
class SchedulingConfig
