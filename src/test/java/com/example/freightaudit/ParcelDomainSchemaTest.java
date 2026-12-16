package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.*;
import com.zaxxer.hikari.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

class ParcelDomainSchemaTest {
    @Test void normalizedIdentitySignedAdjustmentsUnitsAndIndependentObligations() {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_domain")){
            pg.start();
            var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(pg.getUsername());config.setPassword(pg.getPassword());
            try(var source=new HikariDataSource(config)){
                Flyway.configure().dataSource(source).load().migrate();var db=new JdbcTemplate(source);
                UUID dataset=UUID.randomUUID(),input=UUID.randomUUID(),shipment=UUID.randomUUID(),shipment2=UUID.randomUUID(),revision=UUID.randomUUID();
                db.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'synthetic','PARCEL',repeat('a',64),'{}','fixture','A')",dataset);
                db.update("insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by) values(?,'A',?,'TEST','C','CN-US','STANDARD_PARCEL','CNY','LEGACY','fixture')",input,dataset);
                for(var entry:Map.of(shipment,"CN001",shipment2,"CN002").entrySet())db.update("insert into parcel_shipment values(?,'A','TEST',?)",entry.getKey(),entry.getValue());
                assertThrows(org.springframework.dao.DataAccessException.class,()->db.update("insert into parcel_shipment values(?,'A','TEST','cn001')",UUID.randomUUID()));
                assertThrows(org.springframework.dao.DataAccessException.class,()->db.update("insert into parcel_shipment values(?,'A','TEST','CN001')",UUID.randomUUID()));
                String shipmentSql="insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,tracking_normalized,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,remote_authorized,status,origin) values(?,'A',?,?,' cn001 ','CN001',current_date,500,1,1,1,?,false,'HANDED_OVER','LEGACY')";
                assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(shipmentSql,UUID.randomUUID(),input,shipment,"kg"));
                db.update(shipmentSql,revision,input,shipment,"g");
                UUID statement=UUID.randomUUID();db.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,'A','TEST','ST1')",statement);
                UUID original=charge(db,statement,shipment,"L1","ORIGINAL","CNY","100");
                UUID supplement=charge(db,statement,shipment,"L2","SUPPLEMENT","CNY","20");
                UUID credit=charge(db,statement,shipment,"L3","CREDIT","CNY","-30");
                assertThrows(org.springframework.dao.DataAccessException.class,()->charge(db,statement,shipment,"bad-credit","CREDIT","CNY","30"));
                assertThrows(org.springframework.dao.DataAccessException.class,()->charge(db,statement,shipment,"fraction","ORIGINAL","CNY","0.001"));
                assertThrows(org.springframework.dao.DataAccessException.class,()->charge(db,statement,shipment,"unknown-currency","ORIGINAL","XXX","1"));
                adjustment(db,supplement,original,shipment,"SUPPLEMENT","CNY","CONFIRMED");
                adjustment(db,credit,original,shipment,"CREDIT","CNY","CONFIRMED");
                assertThrows(org.springframework.dao.DataAccessException.class,()->adjustment(db,credit,original,shipment,"CREDIT","CNY","CONFIRMED"));
                UUID wrongCurrency=charge(db,statement,shipment,"USD","CREDIT","USD","-1");
                assertThrows(org.springframework.dao.DataAccessException.class,()->adjustment(db,wrongCurrency,original,shipment,"CREDIT","USD","CONFIRMED"));
                UUID otherShipment=charge(db,statement,shipment2,"other","CREDIT","CNY","-1");
                assertThrows(org.springframework.dao.DataAccessException.class,()->adjustment(db,otherShipment,original,shipment2,"CREDIT","CNY","CONFIRMED"));
                UUID adjustmentTarget=charge(db,statement,shipment,"second","CREDIT","CNY","-1");
                assertThrows(org.springframework.dao.DataAccessException.class,()->adjustment(db,adjustmentTarget,credit,shipment,"CREDIT","CNY","CONFIRMED"));
                BigDecimal net=db.queryForObject("select o.original_amount+coalesce(sum(s.original_amount),0) from charge_revision o left join charge_adjustment a on a.target_revision_id=o.id and a.state='CONFIRMED' left join charge_revision s on s.id=a.source_revision_id where o.id=? group by o.id",BigDecimal.class,original);
                assertEquals(0,new BigDecimal("90").compareTo(net));
                assertEquals(0,db.queryForObject("select count(*) from information_schema.columns where table_name='charge_adjustment' and column_name like '%amount%'",Integer.class));
                assertThrows(org.springframework.dao.DataAccessException.class,()->db.update("update charge_revision set space='B' where id=?",original));
                UUID run=UUID.randomUUID(),tariff=UUID.randomUUID();
                db.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'STARTING','test',current_date)",run,dataset);
                db.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author) values(?,'A','TEST','C',current_date,current_date,5000,'{}','fixture')",tariff);
                String expected="insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula) values(?,'A',?, ?,?,'BASE','CNY',10,'{}')";
                db.update(expected,UUID.randomUUID(),run,revision,tariff);
                assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(expected,UUID.randomUUID(),run,revision,tariff));
                assertEquals(1,db.queryForObject("select count(*) from expected_charge where run_id=?",Integer.class,run));
                assertEquals(0,new BigDecimal("10").compareTo(db.queryForObject("select sum(amount) from expected_charge where run_id=?",BigDecimal.class,run)));
            }
        }
    }
    private static UUID charge(JdbcTemplate db,UUID statement,UUID shipment,String external,String kind,String currency,String amount) {
        UUID charge=UUID.randomUUID(),revision=UUID.randomUUID();
        db.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,'A',?,?,'CONFIRMED')",charge,statement,external);
        db.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,original_amount,origin) values(?,'A',?,1,?,'CN001','BASE',?,?,?,'LEGACY')",revision,charge,shipment,kind,currency,new BigDecimal(amount));
        return revision;
    }
    private static void adjustment(JdbcTemplate db,UUID from,UUID to,UUID shipment,String kind,String currency,String state) {
        db.update("insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,shipment_id,currency,state,reason) values(?,'A',?,?,?,?,?,?,'synthetic link')",UUID.randomUUID(),from,to,kind,shipment,currency,state);
    }
}
