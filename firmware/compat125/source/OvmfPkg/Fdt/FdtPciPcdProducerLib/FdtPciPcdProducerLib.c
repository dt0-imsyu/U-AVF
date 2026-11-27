/* SPDX-License-Identifier: BSD-2-Clause-Patent */
#include <Uefi.h>
#include <Library/DebugLib.h>
#include <Library/PcdLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Library/Compat125Fdt.h>

RETURN_STATUS EFIAPI
FdtPciPcdProducerLibConstructor (VOID)
{
  EFI_STATUS Status;
  FDT_CLIENT_PROTOCOL *Fdt;
  C125_CONFIG Config;
  C125_MAP Map;
  UINT64 Translation = 0;

  /* Do not trust a previous consumer's zero/sentinel/partial initialization.
   * Every consumer independently validates the immutable authoritative DT. */
  Status = PcdSetBoolS (PcdPciDisableBusEnumeration, TRUE);
  if (EFI_ERROR (Status)) {
    return Status;
  }
  Status = PcdSet64S (PcdPciExpressBaseAddress, 0);
  if (EFI_ERROR (Status)) {
    return Status;
  }
  Status = gBS->LocateProtocol (&gFdtClientProtocolGuid, NULL, (VOID **)&Fdt);
  if (EFI_ERROR (Status)) {
    return Status;
  }
  Status = C125ReadHost (Fdt, &Config, &Map);
  if (EFI_ERROR (Status)) {
    DEBUG ((DEBUG_ERROR, "PCI125: producer rejected host: %r\n", Status));
    return Status;
  }
  if (Map.Aperture[C125_IO].Size != 0) {
    Translation = Map.Aperture[C125_IO].Cpu - Map.Aperture[C125_IO].Pci;
  }
  Status = PcdSet64S (PcdPciIoTranslation, Translation);
  if (!EFI_ERROR (Status)) {
    Status = PcdSet64S (PcdPciExpressBaseAddress, Config.Base);
  }
  if (!EFI_ERROR (Status)) {
    Status = PcdSetBoolS (PcdPciDisableBusEnumeration, FALSE);
  }
  return Status;
}
