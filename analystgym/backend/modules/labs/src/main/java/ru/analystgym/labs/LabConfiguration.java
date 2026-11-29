package ru.analystgym.labs;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Связывает общую политику admission с окружением приложения. */
@Configuration
@EnableConfigurationProperties(LabSettings.class)
public class LabConfiguration { }
