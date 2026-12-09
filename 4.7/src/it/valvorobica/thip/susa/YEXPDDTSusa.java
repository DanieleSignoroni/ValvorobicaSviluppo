package it.valvorobica.thip.susa;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.thera.thermfw.base.TimeUtils;
import com.thera.thermfw.base.Trace;
import com.thera.thermfw.batch.BatchRunnable;
import com.thera.thermfw.persist.CachedStatement;
import com.thera.thermfw.persist.ConnectionManager;
import com.thera.thermfw.persist.Factory;
import com.thera.thermfw.persist.KeyHelper;
import com.thera.thermfw.persist.PersistentObject;
import com.thera.thermfw.security.Authorizable;

import it.sauronsoftware.ftp4j.FTPAbortedException;
import it.sauronsoftware.ftp4j.FTPClient;
import it.sauronsoftware.ftp4j.FTPDataTransferException;
import it.sauronsoftware.ftp4j.FTPException;
import it.sauronsoftware.ftp4j.FTPIllegalReplyException;
import it.thera.thip.base.azienda.Azienda;
import it.thera.thip.base.comuniVenAcq.DdtTes;
import it.thera.thip.base.comuniVenAcq.DdtTesTM;
import it.thera.thip.vendite.documentoVE.DdtTestataVendita;
import it.valvorobica.thip.vendite.documentoVE.YDdtTestataVendita;
import it.valvorobica.thip.vendite.documentoVE.brt.YExpDDTBartolini;
import it.valvorobica.thip.vendite.documentoVE.susa.IntegrazioneCorriereSusa;

/**
 *
 * <p></p>
 *
 * <p>
 * Company: Softre Solutions<br>
 * Author: Daniele Signoroni<br>
 * Date: 29/08/2025
 * </p>
 */

/*
 * Revisions:
 * Number   Date        Owner    Description
 * 72102    29/08/2025  DSSOF3   Prima stesura
 */

public class YEXPDDTSusa extends BatchRunnable implements Authorizable {

	protected Date iDateFrom;

	protected Date iDateTo;

	public Date getDateFrom() {
		return iDateFrom;
	}

	public void setDateFrom(Date iDateFrom) {
		this.iDateFrom = iDateFrom;
	}

	public Date getDateTo() {
		return iDateTo;
	}

	public void setDateTo(Date iDateTo) {
		this.iDateTo = iDateTo;
	}

	public YEXPDDTSusa() {
		setDateFrom(TimeUtils.getCurrentDate());
		setDateTo(TimeUtils.getCurrentDate());
	}

	@Override
	protected boolean run() {
		boolean isOk = true;
		try {
			if (getBatchJob().getFromScheduledJob()) { // Se e' lanciato da schedulatore allora prendo date odierne
				setDateFrom(TimeUtils.getCurrentDate());
				setDateTo(TimeUtils.getCurrentDate());
			}
			isOk = esportaBolleVersoFtpSusa();
		}catch (Exception e) {
			output.println("Eccezzione non gestita, controllare i log");
			e.printStackTrace(Trace.excStream);
		}
		return isOk;
	}

	@SuppressWarnings("rawtypes")
	protected boolean esportaBolleVersoFtpSusa() throws SQLException {
		boolean isOk = true;
		IntegrazioneCorriereSusa integrazioneSusa = (IntegrazioneCorriereSusa) Factory.createObject(IntegrazioneCorriereSusa.class);
		List ddts = recuperaListaDDT();
		if(ddts.size() > 0) {
			output.println(">> procedo con la generazione del file...");
			File file = IntegrazioneCorriereSusa.generaFileTracciato2_3_Susa(ddts);
			if(file != null) {
				output.println(">> file generato : "+file.getAbsolutePath());
				//..Esporto il file verso l'FTP di Susa
				//..In seguito se ho correttamente posizionato il file nell'area FTP flaggo i DDT come processati
				Iterator iterDdts = ddts.iterator();
				int rcSave = 0;
				while(rcSave >= 0 && iterDdts.hasNext()) {
					DdtTestataVendita ddt = (DdtTestataVendita) iterDdts.next();
					int rc = IntegrazioneCorriereSusa.flaggaComeProcessatiDocumentiVenditaAppartenentiDDT(ddt.getKey(), YExpDDTBartolini.PROCESSATO);
					if(rc < 0)
						rcSave = rc;
					else
						rcSave += rc;
				}
				if(file != null && rcSave > 0) {
					output.println(">> tentativo di connessione all'ftp...");
					FTPClient ftpClient = new FTPClient();
					try (InputStream inputStream = new FileInputStream(file)) {
						ftpClient.connect(integrazioneSusa.getIp_fpt());
						output.println(">> connessione all'ftp "+integrazioneSusa.getIp_fpt()+" avvenuta correttamente");
						ftpClient.setPassive(true);
						ftpClient.login(integrazioneSusa.getUsername_ftp(), integrazioneSusa.getPassword_ftp());
						output.println(">> login all'ftp avvenuto correttamente");
						ftpClient.upload(file);
						output.println(">> file "+file.getName()+" caricato correttamente");

					} catch (IOException | IllegalStateException | FTPIllegalReplyException | FTPException | FTPDataTransferException | FTPAbortedException ex) {
						if(ex instanceof ConnectException) {
							output.println("Impossibile connettersi verso l'FTP");
						}
						ex.printStackTrace(Trace.excStream);
						isOk = false;
					} finally {
						try {
							if (ftpClient.isConnected()) {
								try {
									ftpClient.disconnect(true);
									output.println(">> disconnessione dall'ftp avvenuta correttamente");
								} catch (IllegalStateException | FTPIllegalReplyException | FTPException e) {
									e.printStackTrace(Trace.excStream);
									isOk = false;
								}
							}
						} catch (IOException ex) {
							ex.printStackTrace(Trace.excStream);
							isOk = false;
						}
					}
					if(isOk) {
						output.println(">> tutto ok...flaggo i ddt come processati... ");
						ConnectionManager.commit();
					}else {
						output.println(">> ci sono stati errori...termino");
						ConnectionManager.rollback();
					}
				}
			}
		}
		return isOk;
	}

	@SuppressWarnings({ "rawtypes" })
	public List<DdtTestataVendita> recuperaListaDDT() {
		SimpleDateFormat formatSQL = new SimpleDateFormat("yyyyMMdd");
		List<DdtTestataVendita> ddts = new ArrayList<DdtTestataVendita>();
		String SELECT_DD_TES = "SELECT "
				+ "	D.ID_AZIENDA , "
				+ "	D.ID_NUMERO_DDT , "
				+ " D.ID_ANNO_DDT, "
				+ "	D.DATA_DDT , "
				+ "	D.TIPO_DDT "
				+ "FROM "
				+ "	THIP.DDT_TES D "
				+ "INNER JOIN THIP.DOC_VEN_TES T "
				+ "ON "
				+ "	D.ID_AZIENDA = T.ID_AZIENDA "
				+ "	AND D.TIPO_DDT = T.TIPO_BOLLA "
				+ "	AND D.ID_NUMERO_DDT = T.NUMERO_BOLLA "
				+ "	AND D.DATA_DDT = T.DATA_BOLLA";
		String WHERE_DDT_TES = " WHERE D." + DdtTesTM.ID_AZIENDA + " = '" + Azienda.getAziendaCorrente() + "' " + "AND "
				+ DdtTesTM.DATA_DDT + " BETWEEN '" + formatSQL.format(getDateFrom()) + "' AND '"
				+ formatSQL.format(getDateTo()) + "' ";
		if (Azienda.getAziendaCorrente().equals("001")) {// se valvorobica
			WHERE_DDT_TES += " AND D." + DdtTesTM.VETTORE1 + " = '001682' ";
		} else if (Azienda.getAziendaCorrente().equals("002")) {// se aellebi
			WHERE_DDT_TES += " AND D." + DdtTesTM.VETTORE1 + " IN ('000037','000022') ";
		}
		WHERE_DDT_TES += " AND "+DdtTesTM.TIPO_DDT+" = '"+DdtTes.TIPO_DDT_VEN+"' AND D.FLAG_RIS_UTE_3 != '"+YExpDDTBartolini.PROCESSATO+"' ";
		WHERE_DDT_TES += "AND ( "
				+ "         (D.ID_AZIENDA = '001' "
				+ "		AND T.R_CAU_DOC_VEN NOT IN ('IC3')) "
				+ "		OR (D.ID_AZIENDA <> '001' "
				+ "			AND T.R_CAU_DOC_VEN NOT IN ('IC2')) "
				+ "    )";
		String GROUP_BY = "GROUP BY "
				+ "	D.ID_AZIENDA , "
				+ "	D.ID_NUMERO_DDT , "
				+ " D.ID_ANNO_DDT, "
				+ "	D.DATA_DDT , "
				+ "	D.TIPO_DDT";
		String ORDER_BY = " ORDER BY D." + DdtTesTM.DATA_DDT + " ASC ";
		SELECT_DD_TES += WHERE_DDT_TES + GROUP_BY + ORDER_BY;
		List<String> keys = new ArrayList<String>();
		ResultSet rs = null;
		CachedStatement cs = null;
		try {
			cs = new CachedStatement(SELECT_DD_TES);
			rs = cs.executeQuery();
			while(rs.next()) {
				keys.add(KeyHelper.buildObjectKey(new String[] {
						rs.getString(DdtTesTM.ID_AZIENDA),
						rs.getString(DdtTesTM.ID_ANNO_DDT),
						rs.getString(DdtTesTM.ID_NUMERO_DDT),
						rs.getString(DdtTesTM.TIPO_DDT),
				}));
			}
		} catch (SQLException e) {
			e.printStackTrace(Trace.excStream);
		}finally {
			try {
				if(rs != null) {
					rs.close();
				}
				if(cs != null) {
					cs.free();
				}
			}catch (SQLException e) {
				e.printStackTrace(Trace.excStream);
			}
		}
		for (Iterator iterator = keys.iterator(); iterator.hasNext();) {
			String key = (String) iterator.next();
			try {
				ddts.add((DdtTestataVendita) YDdtTestataVendita.elementWithKey(YDdtTestataVendita.class, key, PersistentObject.NO_LOCK));
			} catch (SQLException e) {
				e.printStackTrace(Trace.excStream);
			}

		}
		output.println("Where per DDT : " + SELECT_DD_TES + " \n, trovati :" + ddts.size() + " DDT");
		return ddts;
	}

	@Override
	protected String getClassAdCollectionName() {
		return "YEXPDDTSusa";
	}

}