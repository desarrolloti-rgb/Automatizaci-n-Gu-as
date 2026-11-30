package com.calimport.guias.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import com.calimport.guias.model.Repartidor;
import com.calimport.guias.model.Rol;
import com.calimport.guias.repository.RepartidorRepository;

import jakarta.persistence.EntityManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El login cuando SAP le pasó un correo a otro empleado, contra la base de verdad (H2 con la
 * restricción única del correo): con un mock no se ve que Hibernate ejecuta los INSERT antes
 * que los UPDATE al hacer flush, que es justo lo que hacía chocar el correo.
 */
@SpringBootTest
@Transactional
class RepartidorServiceCorreoTest {

    @Autowired
    private RepartidorService service;

    @Autowired
    private RepartidorRepository repartidorRepository;

    @Autowired
    private EntityManager entityManager;

    private void existe(int employeeId, String nombre, String email) {
        Repartidor repartidor = new Repartidor();
        repartidor.setEmployeeId(employeeId);
        repartidor.setNombre(nombre);
        repartidor.setEmail(email);
        repartidor.setActivo(true);
        repartidorRepository.saveAndFlush(repartidor);
    }

    @Test
    void unCorreoQueSapReasignoPasaAlEmpleadoNuevoYElAnteriorQuedaInactivo() {
        existe(97, "Larry Andia", "despachador2@calimport.cl");

        service.upsertDesdeSap(120, "Nuevo Despachador", "despachador2@calimport.cl", true, Rol.Despachador);
        entityManager.flush();
        entityManager.clear();

        Repartidor nuevo = repartidorRepository.findById(120).orElseThrow();
        assertEquals("despachador2@calimport.cl", nuevo.getEmail());
        assertTrue(nuevo.isActivo());

        // No se borra: sus guías lo siguen nombrando.
        Repartidor anterior = repartidorRepository.findById(97).orElseThrow();
        assertFalse(anterior.isActivo());
        assertNotEquals("despachador2@calimport.cl", anterior.getEmail());
        assertEquals("Larry Andia", anterior.getNombre());
    }

    @Test
    void elCorreoLiberadoNoChocaSiSeLiberaDosVeces() {
        // El correo de reemplazo lleva el id, así que dos liberaciones no chocan entre sí.
        existe(96, "Rodrigo Idro", "despachador@calimport.cl");
        existe(97, "Larry Andia", "despachador2@calimport.cl");

        service.upsertDesdeSap(120, "Uno", "despachador@calimport.cl", true, Rol.Despachador);
        service.upsertDesdeSap(121, "Dos", "despachador2@calimport.cl", true, Rol.Despachador);
        entityManager.flush();

        assertFalse(repartidorRepository.findById(96).orElseThrow().isActivo());
        assertFalse(repartidorRepository.findById(97).orElseThrow().isActivo());
    }

    @Test
    void elMismoEmpleadoConSuMismoCorreoNoSeLibera() {
        existe(97, "Larry Andia", "despachador2@calimport.cl");

        service.upsertDesdeSap(97, "Larry Andia", "despachador2@calimport.cl", true, Rol.Despachador);
        entityManager.flush();
        entityManager.clear();

        Repartidor mismo = repartidorRepository.findById(97).orElseThrow();
        assertEquals("despachador2@calimport.cl", mismo.getEmail());
        assertTrue(mismo.isActivo());
    }
}
