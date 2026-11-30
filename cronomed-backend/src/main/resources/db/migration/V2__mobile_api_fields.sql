-- Extensao aditiva: os clientes Web existentes continuam compativeis.
ALTER TABLE users ADD COLUMN cpf VARCHAR(14);
ALTER TABLE users ADD COLUMN phone VARCHAR(30);
ALTER TABLE users ADD COLUMN phone_secondary VARCHAR(30);
ALTER TABLE users ADD COLUMN whatsapp VARCHAR(30);
ALTER TABLE users ADD COLUMN email_secondary VARCHAR(180);
ALTER TABLE users ADD COLUMN birth VARCHAR(10);
ALTER TABLE medications ADD COLUMN compartment_number INTEGER;
ALTER TABLE medications ADD COLUMN repeat_minutes INTEGER NOT NULL DEFAULT 5;
ALTER TABLE medications ADD COLUMN starts_on DATE;
ALTER TABLE medications ADD COLUMN duration_days INTEGER NOT NULL DEFAULT 0;
UPDATE medications SET compartment_number = (SELECT index_number FROM compartments c WHERE c.id = medications.compartment_id) WHERE compartment_id IS NOT NULL;
ALTER TABLE medications ADD CONSTRAINT ck_mobile_compartment CHECK (compartment_number BETWEEN 1 AND 6);
ALTER TABLE medications ADD CONSTRAINT ck_mobile_repeat CHECK (repeat_minutes IN (2,5,10,15));

-- Slots digitais anteriores ao Android/API recebem um numero estavel; medicamentos fisicos preservam o seu.
WITH numbered AS (
 SELECT id, ROW_NUMBER() OVER (PARTITION BY patient_id ORDER BY created_at,id) AS slot
 FROM medications WHERE compartment_id IS NULL AND deleted_at IS NULL
)
UPDATE medications SET compartment_number = numbered.slot FROM numbered
WHERE medications.id = numbered.id AND numbered.slot <= 6
AND NOT EXISTS (SELECT 1 FROM medications other WHERE other.patient_id=medications.patient_id
 AND other.id<>medications.id AND other.compartment_number=numbered.slot AND other.deleted_at IS NULL);
