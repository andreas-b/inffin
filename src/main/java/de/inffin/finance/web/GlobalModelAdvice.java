package de.inffin.finance.web;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
public class GlobalModelAdvice {
    private final String appVersion;

    public GlobalModelAdvice(ObjectProvider<BuildProperties> buildProperties) {
        BuildProperties props = buildProperties.getIfAvailable();
        this.appVersion = props != null ? props.getVersion() : "dev";
    }

    @ModelAttribute("appVersion")
    public String appVersion() {
        return appVersion;
    }
}
