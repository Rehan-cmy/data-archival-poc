package com.lifetrenz.darp.web;

import com.lifetrenz.darp.registry.ConnectionTestResult;
import com.lifetrenz.darp.registry.RegistryService;
import com.lifetrenz.darp.registry.Views;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class RegistryController {

    private final RegistryService service;

    public RegistryController(RegistryService service) {
        this.service = service;
    }

    @GetMapping("/environments")
    public List<Views.EnvironmentView> environments() {
        return service.environments();
    }

    @GetMapping("/environments/{id}/databases")
    public List<Views.DatabaseView> databases(@PathVariable long id) {
        return service.databases(id);
    }

    @GetMapping("/storage-locations")
    public List<Views.StorageView> storageLocations() {
        return service.storageLocations();
    }

    @PostMapping("/databases/{id}/test")
    public ConnectionTestResult test(@PathVariable long id) {
        return service.test(id);
    }
}
