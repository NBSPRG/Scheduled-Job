package com.example.jobscheduler

import com.example.jobscheduler.config.SchedulerProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication

@SpringBootApplication
@EnableConfigurationProperties(SchedulerProperties::class)
class JobSchedulerApplication

fun main(args: Array<String>) {
    runApplication<JobSchedulerApplication>(*args)
}
